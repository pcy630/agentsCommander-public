using System;
using System.IO;
using System.Text;
using System.Collections.Generic;
using System.ComponentModel;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

// Windows local-volume reader. Each single component is opened relative to its retained parent
// handle with FILE_OPEN_REPARSE_POINT. No descendant operation reopens a full pathname.
class WorkspaceFiles {
    const uint DirectoryFlag = 0x10, ReparseFlag = 0x400;
    const uint OpenReparse = 0x00200000, BackupSemantics = 0x02000000;
    const long MaxBytes = 104857600;
    static readonly Stream Output = Console.OpenStandardOutput();
    static readonly StreamReader Input = new StreamReader(Console.OpenStandardInput(), Encoding.ASCII);
    [StructLayout(LayoutKind.Sequential)]
    struct Info {
        public uint Attributes;
        public System.Runtime.InteropServices.ComTypes.FILETIME Creation, Access, Modified;
        public uint Volume, SizeHigh, SizeLow, Links, IndexHigh, IndexLow;
        public long Size { get { return ((long)SizeHigh << 32) | SizeLow; } }
    }
    [StructLayout(LayoutKind.Sequential)]
    struct UnicodeString { public ushort Length, MaximumLength; public IntPtr Buffer; }
    [StructLayout(LayoutKind.Sequential)]
    struct ObjectAttributes {
        public int Length;
        public IntPtr RootDirectory, ObjectName;
        public uint Attributes;
        public IntPtr SecurityDescriptor, SecurityQualityOfService;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct IoStatus { public IntPtr Status; public UIntPtr Information; }
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern SafeFileHandle CreateFile(string name, uint access, uint share, IntPtr security,
        uint disposition, uint flags, IntPtr template);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool GetFileInformationByHandle(SafeFileHandle file, out Info info);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern uint GetFileType(SafeFileHandle file);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    static extern uint GetDriveType(string root);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern uint GetFinalPathNameByHandle(SafeFileHandle file, StringBuilder path, uint length, uint flags);
    [DllImport("ntdll.dll")]
    static extern int NtCreateFile(out SafeFileHandle file, uint access, ref ObjectAttributes attributes,
        out IoStatus status, IntPtr allocationSize, uint fileAttributes, uint share, uint disposition,
        uint options, IntPtr eaBuffer, uint eaLength);
    [DllImport("ntdll.dll")]
    static extern int NtQueryDirectoryFile(SafeFileHandle file, IntPtr eventHandle, IntPtr apcRoutine,
        IntPtr apcContext, out IoStatus status, IntPtr buffer, uint length, int informationClass,
        [MarshalAs(UnmanagedType.U1)] bool singleEntry, IntPtr fileName,
        [MarshalAs(UnmanagedType.U1)] bool restart);
    [DllImport("ntdll.dll")]
    static extern uint RtlNtStatusToDosError(int status);

    class Rejected : Exception { public Rejected(string code) : base(code) {} }
    static void Text(string value) {
        byte[] bytes = Encoding.ASCII.GetBytes(value + "\n"); Output.Write(bytes, 0, bytes.Length); Output.Flush();
    }
    static void Frame(int count) {
        byte[] header = { (byte)(count >> 24), (byte)(count >> 16), (byte)(count >> 8), (byte)count };
        Output.Write(header, 0, 4);
    }
    static string Decode(string value) { return Encoding.UTF8.GetString(Convert.FromBase64String(value)); }
    static string Encode(string value) { return Convert.ToBase64String(Encoding.UTF8.GetBytes(value)); }
    static string[] Parts(string value) {
        if (value.Length == 0) return new string[0];
        string[] parts = value.Split('/');
        foreach (string part in parts)
            if (part.Length == 0 || part == "." || part == ".." || part.Equals(".git", StringComparison.OrdinalIgnoreCase)
                || part.IndexOfAny(new char[] { '\\', ':', '\0' }) >= 0 || part.EndsWith(".") || part.EndsWith(" "))
                throw new Rejected("INVALID_PATH");
        return parts;
    }
    static Info Stat(SafeFileHandle file) {
        Info info;
        if (!GetFileInformationByHandle(file, out info)) throw new Win32Exception(Marshal.GetLastWin32Error());
        return info;
    }
    static void RejectGitName(SafeFileHandle file) {
        // FILE_NAME_NORMALIZED | VOLUME_NAME_NONE expands 8.3 aliases on the actual opened object.
        // This never opens a pathname; containment remains anchored to the native handle hierarchy.
        var name = new StringBuilder(512);
        uint length = GetFinalPathNameByHandle(file, name, (uint)name.Capacity, 4);
        if (length == 0) throw new Win32Exception(Marshal.GetLastWin32Error());
        if (length >= name.Capacity) {
            if (length > 32768) throw new IOException("Normalized file name exceeds limit");
            name = new StringBuilder((int)length + 1);
            length = GetFinalPathNameByHandle(file, name, (uint)name.Capacity, 4);
            if (length == 0) throw new Win32Exception(Marshal.GetLastWin32Error());
            if (length >= name.Capacity) throw new IOException("Normalized file name changed");
        }
        if (Path.GetFileName(name.ToString().TrimEnd('\\')).Equals(".git", StringComparison.OrdinalIgnoreCase))
            throw new Rejected("INVALID_PATH");
    }
    static SafeFileHandle Validate(SafeFileHandle file, bool directory, bool selected = false) {
        try {
            Info info = Stat(file);
            if ((info.Attributes & ReparseFlag) != 0 || ((info.Attributes & DirectoryFlag) != 0) != directory
                || GetFileType(file) != 1) throw new Rejected("INVALID_PATH");
            if (selected) RejectGitName(file);
            return file;
        } catch { file.Dispose(); throw; }
    }
    static SafeFileHandle OpenDrive(string drive) {
        var file = CreateFile("\\\\?\\" + drive, 0x100081u, 7, IntPtr.Zero, 3, OpenReparse | BackupSemantics, IntPtr.Zero);
        if (file.IsInvalid) { int error = Marshal.GetLastWin32Error(); file.Dispose(); throw new Win32Exception(error); }
        return Validate(file, true);
    }
    static SafeFileHandle OpenAt(SafeFileHandle parent, string name, bool directory, bool selected = true) {
        // The object manager receives exactly one component and the existing parent FILE_OBJECT.
        // Sharing permits ordinary edits and renames; containment does not depend on path locks.
        if (name.Length == 0 || name.Length > 32766 || name.IndexOfAny(new char[] { '/', '\\', ':', '\0' }) >= 0
            || name == "." || name == "..") throw new Rejected("INVALID_PATH");
        var unicode = new UnicodeString {
            Length = (ushort)(name.Length * 2), MaximumLength = (ushort)(name.Length * 2 + 2),
            Buffer = Marshal.StringToHGlobalUni(name)
        };
        IntPtr namePointer = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(UnicodeString)));
        try {
            Marshal.StructureToPtr(unicode, namePointer, false);
            var attributes = new ObjectAttributes {
                Length = Marshal.SizeOf(typeof(ObjectAttributes)), RootDirectory = parent.DangerousGetHandle(),
                ObjectName = namePointer, Attributes = 0x1040 // OBJ_CASE_INSENSITIVE | OBJ_DONT_REPARSE
            };
            SafeFileHandle file; IoStatus io;
            int status = NtCreateFile(out file, directory ? 0x100081u : 0x80100080u, ref attributes, out io,
                IntPtr.Zero, 0, 7, 1, OpenReparse | 0x20u | (directory ? 1u : 0x40u), IntPtr.Zero, 0);
            if (status < 0) {
                if (file != null) file.Dispose();
                if (status == unchecked((int)0xC000050B) || status == unchecked((int)0xC00000BA))
                    throw new Rejected("INVALID_PATH");
                throw new Win32Exception((int)RtlNtStatusToDosError(status));
            }
            return Validate(file, directory, selected);
        } finally { Marshal.FreeHGlobal(namePointer); Marshal.FreeHGlobal(unicode.Buffer); }
    }
    static SafeFileHandle Descend(SafeFileHandle parent, string[] parts, List<SafeFileHandle> handles, bool selected = true) {
        foreach (string part in parts) { parent = OpenAt(parent, part, true, selected); handles.Add(parent); }
        return parent;
    }
    static void Close(List<SafeFileHandle> handles) {
        for (int n = handles.Count - 1; n >= 0; n--) handles[n].Dispose();
    }
    static bool Same(Info a, Info b) {
        return a.Volume == b.Volume && a.IndexHigh == b.IndexHigh && a.IndexLow == b.IndexLow
            && a.Size == b.Size && a.Attributes == b.Attributes
            && a.Modified.dwHighDateTime == b.Modified.dwHighDateTime
            && a.Modified.dwLowDateTime == b.Modified.dwLowDateTime;
    }
    static void List(SafeFileHandle root, string relative) {
        var handles = new List<SafeFileHandle>();
        IntPtr buffer = Marshal.AllocHGlobal(65536);
        try {
            var directory = Descend(root, Parts(relative), handles);
            bool restart = true;
            while (true) {
                IoStatus io;
                int status = NtQueryDirectoryFile(directory, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, out io,
                    buffer, 65536, 1, false, IntPtr.Zero, restart);
                restart = false;
                if (status == unchecked((int)0x80000006)) break; // STATUS_NO_MORE_FILES
                if (status < 0) throw new Win32Exception((int)RtlNtStatusToDosError(status));
                int used = checked((int)io.Information.ToUInt64());
                int offset = 0;
                while (true) {
                    // FILE_DIRECTORY_INFORMATION has a fixed 64-byte header followed by UTF-16 name.
                    if (offset < 0 || offset > used - 64) throw new IOException("Invalid directory record");
                    IntPtr entry = IntPtr.Add(buffer, offset);
                    int next = Marshal.ReadInt32(entry, 0), nameBytes = Marshal.ReadInt32(entry, 60);
                    if (nameBytes < 0 || (nameBytes & 1) != 0 || nameBytes > used - offset - 64)
                        throw new IOException("Invalid directory name");
                    string name = Marshal.PtrToStringUni(IntPtr.Add(entry, 64), nameBytes / 2);
                    if (name != "." && name != ".." && !name.Equals(".git", StringComparison.OrdinalIgnoreCase)) {
                        uint flags = unchecked((uint)Marshal.ReadInt32(entry, 56));
                        string kind = (flags & (ReparseFlag | 0x40)) != 0 ? "UNAVAILABLE"
                            : ((flags & DirectoryFlag) != 0 ? "DIRECTORY" : "FILE");
                        long size = kind == "FILE" ? Marshal.ReadInt64(entry, 40) : 0;
                        Text("ENTRY\t" + Encode(name) + "\t" + kind + "\t" + size);
                    }
                    if (next == 0) break;
                    if (next < 64 || next > used - offset) throw new IOException("Invalid directory offset");
                    offset += next;
                }
            }
            Text("DONE");
        } finally { Marshal.FreeHGlobal(buffer); Close(handles); }
    }
    static void Copy(SafeFileHandle root, string relative) {
        var handles = new List<SafeFileHandle>();
        try {
            string[] names = Parts(relative);
            if (names.Length == 0) throw new Rejected("INVALID_PATH");
            string[] ancestors = new string[names.Length - 1]; Array.Copy(names, ancestors, ancestors.Length);
            var parent = Descend(root, ancestors, handles);
            using (var file = OpenAt(parent, names[names.Length - 1], false)) {
                Info before = Stat(file);
                Text("FILE\t" + before.Size);
                if (Input.ReadLine() != "COPY") return;
                string error = null;
                try {
                    using (var bytes = new FileStream(file, FileAccess.Read, 16384, false)) {
                        byte[] buffer = new byte[16384]; long total = 0;
                        for (int count; (count = bytes.Read(buffer, 0, buffer.Length)) != 0;) {
                            total += count;
                            if (total > MaxBytes) throw new Rejected("DOWNLOAD_LIMIT_EXCEEDED");
                            Frame(count); Output.Write(buffer, 0, count);
                        }
                        if (total != before.Size || !Same(before, Stat(file))) throw new Rejected("FILES_CHANGED");
                    }
                } catch (Rejected failure) { error = failure.Message; }
                catch (IOException) { error = "FILES_UNAVAILABLE"; }
                Frame(0); Text(error == null ? "DONE" : "ERR\t" + error);
            }
        } finally { Close(handles); }
    }
    static int Main(string[] args) {
        var handles = new List<SafeFileHandle>();
        try {
            string rootName = Decode(args[0]);
            string drive = Path.GetPathRoot(rootName);
            if (drive.Length != 3 || drive[1] != ':' || GetDriveType(drive) != 3 || Path.GetFullPath(rootName) != rootName)
                throw new Rejected("INVALID_PATH");
            var root = OpenDrive(drive); handles.Add(root);
            root = Descend(root, rootName.Substring(drive.Length).Split(new char[] { '\\' }, StringSplitOptions.RemoveEmptyEntries), handles, false);
            Text("READY");
            for (string command; (command = Input.ReadLine()) != null;) {
                if (command.Length > 32768) throw new Rejected("INVALID_PATH");
                string[] fields = command.Split('\t');
                if (fields.Length != 2) throw new Rejected("INVALID_PATH");
                if (fields[0] == "LIST") List(root, Decode(fields[1]));
                else if (fields[0] == "OPEN") Copy(root, Decode(fields[1]));
                else throw new Rejected("INVALID_PATH");
            }
            return 0;
        } catch (Rejected failure) { Text("ERR\t" + failure.Message); }
        catch (Win32Exception failure) {
            Text("ERR\t" + (failure.NativeErrorCode == 2 || failure.NativeErrorCode == 3 ? "FILES_NOT_FOUND"
                : (failure.NativeErrorCode == 267 || failure.NativeErrorCode == 1920 || failure.NativeErrorCode == 1921
                    ? "INVALID_PATH" : "FILES_UNAVAILABLE")));
        }
        catch (Exception) { Text("ERR\tFILES_UNAVAILABLE"); }
        finally { Close(handles); }
        return 1;
    }
}
