// Test-copy members only: mutate an already-open directory using the real Windows filesystem control.
[DllImport("kernel32.dll", SetLastError = true)]
static extern bool DeviceIoControl(SafeFileHandle handle, uint code, byte[] input, int inputLength,
    IntPtr output, int outputLength, out int returned, IntPtr overlapped);
static void MutateDirectory(string path, string target) {
    byte[] substitute = Encoding.Unicode.GetBytes("\\??\\" + target);
    byte[] printable = Encoding.Unicode.GetBytes(target);
    byte[] data = new byte[16 + substitute.Length + 2 + printable.Length + 2];
    using (var writer = new BinaryWriter(new MemoryStream(data))) {
        writer.Write(0xA0000003u); // IO_REPARSE_TAG_MOUNT_POINT
        writer.Write((ushort)(data.Length - 8)); writer.Write((ushort)0);
        writer.Write((ushort)0); writer.Write((ushort)substitute.Length);
        writer.Write((ushort)(substitute.Length + 2)); writer.Write((ushort)printable.Length);
        writer.Write(substitute); writer.Write((ushort)0); writer.Write(printable); writer.Write((ushort)0);
    }
    using (var directory = CreateFile("\\\\?\\" + path, 0x40000000u, 7, IntPtr.Zero, 3,
        OpenReparse | BackupSemantics, IntPtr.Zero)) {
        if (directory.IsInvalid) throw new Win32Exception(Marshal.GetLastWin32Error());
        int returned;
        if (!DeviceIoControl(directory, 0x000900A4, data, data.Length, IntPtr.Zero, 0, out returned, IntPtr.Zero))
            throw new Win32Exception(Marshal.GetLastWin32Error());
    }
}
