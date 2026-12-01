"""Installation registry and guarded backup/restore checks for the Compose format profile."""
from __future__ import annotations

import argparse
import base64
import contextlib
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import stat
import tempfile

import opsutil
import role_policy
import offline_roles
from install.layout import release_schema_version

MOUNT="/run/agentsmaster-format"
REGISTRY="format-compose.json"
MOUNT_PIN="format-mount.properties"
APP_UID=10001
IDENTIFIER=re.compile(r"[a-z][a-z0-9_]{0,62}")
CLUSTER=re.compile(r"[A-Za-z0-9_.-]{1,128}")
CONFIG=re.compile(r"[a-z0-9][a-z0-9_-]{0,63}\.properties")
SYSTEM_ID=re.compile(r"[1-9][0-9]{0,19}")


def identifier(value):
    opsutil.require(isinstance(value,str) and IDENTIFIER.fullmatch(value),"invalid PostgreSQL identifier")
    return value


def separate(path,*others):
    for other in others:
        other=Path(other).resolve()
        opsutil.require(path!=other and path not in other.parents and other not in path.parents,
                        "format ledger must be independently retained outside installation and archives")


def protected_file(path, directory, limit=32768):
    opsutil.require(path.parent==directory and not path.is_symlink(),"format ledger file link")
    st=path.lstat()
    owner=directory.stat().st_uid
    opsutil.require(stat.S_ISREG(st.st_mode) and st.st_uid==owner and not(st.st_mode&0o022)
                    and 0<st.st_size<=limit,"format ledger file protection invalid")
    with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW),"rb") as file:
        result=file.read(limit+1)
        made=os.fstat(file.fileno())
    opsutil.require(made.st_ino==st.st_ino and made.st_dev==st.st_dev and len(result)==st.st_size,
                    "format ledger file changed")
    return result


def observe(root,*other_paths):
    path=Path(root)
    opsutil.require(path.is_absolute() and path.resolve()==path and not any(p.is_symlink() for p in (path,*path.parents)),
                    "format ledger path is not an absolute real directory")
    st=path.stat()
    opsutil.require(stat.S_ISDIR(st.st_mode) and st.st_uid!=APP_UID and st.st_gid==APP_UID
                    and stat.S_IMODE(st.st_mode)==0o2750,"format ledger must be 2750 and application group read-only")
    separate(path,*other_paths)
    identity=protected_file(path/"ledger-id",path,128).decode("ascii").strip()
    pin=hashlib.sha256(protected_file(path/"trust.pem",path,16384)).hexdigest()
    opsutil.require(opsutil.is_hex64(identity),"format ledger ID is invalid")
    return {"root":str(path),"identity":identity,"public_key_sha256":pin,"device":st.st_dev,"inode":st.st_ino}


def read_registration(install):
    path=Path(install)/REGISTRY
    if not path.exists() and not path.is_symlink():
        return None
    st=path.lstat()
    opsutil.require(stat.S_ISREG(st.st_mode) and st.st_uid==0 and stat.S_IMODE(st.st_mode)==0o600,
                    "format registration must be owned by the local installation operator")
    value=opsutil.read_json(path,limit=8192)
    opsutil.require(set(value)=={"ledger","system_id","address","cluster","file","database","schema","runtime","legacy","maintenance"},
                    "format installation registration is invalid")
    opsutil.require(value["ledger"]==observe(value["ledger"]["root"],install),"registered format ledger changed")
    opsutil.require(CONFIG.fullmatch(value["file"]) and SYSTEM_ID.fullmatch(value["system_id"])
                    and CLUSTER.fullmatch(value["cluster"]),"registered PostgreSQL realm is invalid")
    for key in ("database","schema","runtime","legacy","maintenance"):
        identifier(value[key])
    address=ipaddress.IPv4Address(value["address"])
    opsutil.require(not address.is_loopback,"registered PostgreSQL bridge is invalid")
    return value


def require_mount_pin(install,registration):
    root=Path(install)/"config"
    pin=root/MOUNT_PIN
    if registration is None:
        opsutil.require(not pin.exists() and not pin.is_symlink(),"format mount pin has no local registration")
        return
    opsutil.require(not pin.is_symlink() and pin.is_file(),"installed format mount pin is missing")
    opsutil.require(opsutil.read_properties(pin)==mount_pin(registration["ledger"]),"installed format mount pin differs")


def mount_pin(ledger):
    return {"identity":ledger["identity"],"public-key-sha256":ledger["public_key_sha256"],
            "device":str(ledger["device"]),"inode":str(ledger["inode"])}


def mounted(registration, mount):
    return (registration is not None and mount.get("Type")=="bind" and mount.get("RW") is False
            and mount.get("Destination")==MOUNT and mount.get("Source")==registration["ledger"]["root"])

@contextlib.contextmanager
def locked(registration):
    if registration is None:
        yield
        return
    import fcntl
    path=Path(registration["ledger"]["root"])/"maintenance.lock"
    try:
        with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW),"rb") as lock:
            st=os.fstat(lock.fileno())
            opsutil.require(stat.S_ISREG(st.st_mode) and st.st_uid==path.parent.stat().st_uid
                and not(st.st_mode&0o022),"format ledger lock protection changed")
            fcntl.lockf(lock,fcntl.LOCK_SH|fcntl.LOCK_NB)
            yield
    except OSError as failure:
        raise opsutil.Rejected("format ledger is unavailable or under maintenance") from failure


def _signed(registration, filename):
    root=Path(registration["ledger"]["root"])
    envelope=json.loads(protected_file(root/filename,root))
    payload=base64.b64decode(envelope["payload"],validate=True)
    signature=base64.b64decode(envelope["signature"],validate=True)
    opsutil.require(len(signature)==64 and 0<len(payload)<32768,"format signature envelope invalid")
    with tempfile.TemporaryDirectory(prefix="verify-nul-") as tmp:
        msg,sig=Path(tmp)/"message",Path(tmp)/"signature"
        msg.write_bytes(b"agentsmaster:workflow-format:v1:"+filename.encode("ascii")+b"\n"+payload)
        sig.write_bytes(signature)
        code,_,_=opsutil.run(["openssl","pkeyutl","-verify","-pubin","-inkey",str(root/"trust.pem"),
                            "-rawin","-in",str(msg),"-sigfile",str(sig)],timeout=10)
    opsutil.require(code==0,"format ledger signature rejected")
    return json.loads(payload)


def psql(container,user,database,sql,*,run=opsutil.run):
    identifier(user)
    identifier(database)
    code,data,_=run(["docker","exec","-i",container,"psql","-X","-qAt","-v","ON_ERROR_STOP=1",
                     "-U",user,"-d",database],timeout=20,input_bytes=sql.encode("utf-8"))
    opsutil.require(code==0,"format PostgreSQL observation failed")
    return data.decode("utf-8","strict").strip()


def check_db(registration, container, user, *, run=opsutil.run):
    actual=psql(container,user,registration["database"],
        "select system_identifier::text||'|'||current_setting('cluster_name')||'|'||current_setting('port') "
        "from pg_catalog.pg_control_system();",run=run)
    opsutil.require(actual==registration["system_id"]+"|"+registration["cluster"]+"|5432",
                    "registered format PostgreSQL instance changed")


def checkpoint(install,db_id,pg_user,operation,backup_root,host_root,*,run=opsutil.run):
    registered=read_registration(install)
    if registered is None:
        return None
    separate(Path(registered["ledger"]["root"]),backup_root,host_root)
    check_db(registered,db_id,pg_user,run=run)
    floor=_signed(registered,"format-floor.json")
    mount=registered["ledger"]
    owner=floor["owner"]
    launch=owner.get("launch")
    mark=floor["mark"]
    host=mark.get("host")
    opsutil.require(floor.get("pending") is None and floor.get("restoration") is None and launch
        and launch.get("operation")==operation and launch.get("proofDigest") is None
        and isinstance(host,str) and mark.get("bytes") is True and mark.get("readerFloor")=="bytes-v1"
        and owner["realm"]=={"cluster":registered["cluster"],"port":5432,"systemId":registered["system_id"]},
        "format backup requires a signed matching source checkpoint")
    schema=registered["schema"]
    live=psql(db_id,pg_user,registered["database"],f"""
        select json_build_object('epoch',d.deployment_epoch,'generation',d.generation,'operation',d.maintenance_operation,
           'host',g.host_id,'receipt',g.receipt_id,'writer',g.writer_epoch,'state',g.state,'install',d.install_operation_id,
           'fenced',(not r.rolcanlogin and not exists(select from pg_stat_activity where usename=r.rolname)))
        from "{schema}".container_deployment d cross join "{schema}".wf_projection_format_gate g
        cross join pg_catalog.pg_roles r where d.id=1 and g.singleton and r.rolname='{registered["legacy"]}';
        """,run=run)
    value=json.loads(live)
    opsutil.require(value=={"epoch":launch["epoch"],"generation":launch["generation"],"operation":operation,
        "host":host,"receipt":mark["receipt"],"writer":mark["epoch"],"state":mark["state"],
        "install":owner["installation"]["installOperation"],"fenced":True},"format checkpoint and live database differ")
    return {"ledger":mount,"source_system_id":registered["system_id"],"host":host,"operation":operation,
            "deployment_epoch":launch["epoch"],"generation":launch["generation"],"receipt":mark["receipt"]}


def verify_backup_reference(value,operation):
    opsutil.require(isinstance(value,dict) and set(value)=={"ledger","source_system_id","host","operation",
        "deployment_epoch","generation","receipt"} and value["operation"]==operation
        and SYSTEM_ID.fullmatch(value["source_system_id"]),"invalid format ledger reference")
    mount=value["ledger"]
    opsutil.require(isinstance(mount,dict) and set(mount)=={"root","identity","public_key_sha256","device","inode"}
        and opsutil.is_hex64(mount["identity"]) and opsutil.is_hex64(mount["public_key_sha256"])
        and type(value["deployment_epoch"]) is int and 0<value["deployment_epoch"]<2**63-1
        and type(value["generation"]) is int and value["generation"]>=0,"invalid format ledger identification")
    return value


def prepared_ledger(value,ledger_root,target,bundle):
    opsutil.require((value is None)==(ledger_root is None),"matching external format ledger required")
    if value is None:
        return None
    current=observe(ledger_root,target,bundle)
    opsutil.require(current==value["ledger"],"original external format ledger is required")
    return current


def require_restore_fence(install,plan,manifest,database,*,run=opsutil.run):
    reference=manifest.get("format_ledger")
    registered=read_registration(install)
    if reference is None:
        opsutil.require(registered is None and plan.get("format_ledger") is None,"unexpected format restore registration")
        return
    opsutil.require(registered is not None and plan.get("format_ledger")==reference["ledger"]==registered["ledger"],
        "target must register the original external format ledger")
    opsutil.require(reference["source_system_id"]!=registered["system_id"],"format restore target reuses source PostgreSQL")
    role=registered["maintenance"] if offline_roles.from_manifest(manifest) else manifest["pg"]["user"]
    check_db(registered,database,role,run=run)
    floor=_signed(registered,"format-floor.json")
    target=_signed(registered,"restore-target.json")
    source=floor["owner"]
    installation=target["installation"]
    opsutil.require(floor.get("pending") is None and floor.get("restoration")==target
        and floor["mark"]==target["mark"] and target["mark"]["receipt"]==reference["receipt"]
        and source["realm"]["systemId"]==reference["source_system_id"]
        and source["launch"]["epoch"]==reference["deployment_epoch"] and source["launch"]["operation"]==reference["operation"]
        and source["launch"]["generation"]==reference["generation"]
        and installation["host"]==reference["host"] and installation["installOperation"]==plan["install_operation"]
        and installation["restoreEpoch"]==plan["restore_epoch"]
        and installation["deploymentEpoch"]==reference["deployment_epoch"]+1
        and target["realm"]=={"cluster":registered["cluster"],"port":5432,"systemId":registered["system_id"]}
        and target["database"]==registered["database"] and target["schema"]==registered["schema"]
        and target["legacyRole"]==registered["legacy"],"signed format restore target does not match prepared restore")
    legacy=registered["legacy"]
    fenced=psql(database,role,registered["database"],
        f"select (not rolcanlogin and not exists(select from pg_stat_activity where usename='{legacy}')) "
        f"from pg_catalog.pg_roles where rolname='{legacy}';",run=run)
    opsutil.require(fenced=="t","target legacy login is not disabled")
    return target


def _db_context(args):
    import restore_db_guard
    root=Path(args.install_dir).resolve(strict=True)
    database=restore_db_guard.verify_restore_database(root,args.container,project=args.project)
    return root,database


def role_subject(args):
    return (args.database, args.schema, args.bootstrap, args.runtime, args.legacy,
            args.maintenance, args.installer)


def provision(args):
    _,database=_db_context(args)
    credential=Path(args.credentials)
    opsutil.require(not credential.is_symlink(),"credential path is a symlink")
    opsutil.require_private(credential,"credential")
    passwords=opsutil.read_json(credential,limit=8192)
    sql=role_policy.provision(*role_subject(args),passwords)
    psql(database.container_id,args.bootstrap,args.database,sql)
    return {"result":"ROLE_PROVISIONED","runtime":args.runtime,"legacy":args.legacy,
            "maintenance":args.maintenance,"installer":args.installer}


def provision_restore(args):
    import backup
    import backup_db_guard
    import restore_db_guard
    root,database=_db_context(args)
    plan=opsutil.read_json(root/"restore-plan.json")
    opsutil.require(Path(plan["target"]).resolve()==root and plan["old_project"]==args.project,
                    "restore plan target changed")
    opsutil.require(database.daemon==backup_db_guard.LocalDaemonBinding(**plan["local_daemon"]),"restore Docker connection differs from prepare")
    bundle=Path(plan["backup"])
    manifest=backup.verify(bundle)
    offline=offline_roles.from_manifest(manifest)
    opsutil.require(manifest["schema_version"] == int(release_schema_version()),
                    "offline restore requires a backup at the installed release schema")
    opsutil.require(offline==offline_roles.policy(args.bootstrap,args.installer)
                    and plan[offline_roles.FIELD]==offline and manifest["pg"]=={"container":args.container,"user":args.runtime,"database":args.database}
                    and opsutil.sha256_file(bundle/"manifest.json")==plan["backup_manifest_sha256"],"restore input or offline identity changed")
    db=opsutil.read_properties(root/"config/db.properties")
    opsutil.require(db["schema"]==args.schema and db["username"]==args.runtime and db["url"]==f"jdbc:postgresql://db:5432/{args.database}",
                    "restore database descriptor changed")
    own=psql(database.container_id,args.bootstrap,args.database,
             "select pg_get_userbyid(datdba)=session_user from pg_database where datname=current_database();")
    opsutil.require(own=="t","target bootstrap is not the database owner")
    target_id=psql(database.container_id,args.bootstrap,args.database,"select system_identifier::text from pg_catalog.pg_control_system();")
    opsutil.require(SYSTEM_ID.fullmatch(target_id) and target_id!=manifest["format_ledger"]["source_system_id"],"restore database reuses source")
    restore_db_guard.verify_database_empty(database.container_id,args.bootstrap,args.database)
    credential=Path(args.credentials)
    opsutil.require(not credential.is_symlink(),"credential path is a symlink")
    opsutil.require_private(credential,"credential")
    passwords=opsutil.read_json(credential,limit=8192)
    opsutil.require(passwords.get(args.runtime)==db.get("password"),"restore runtime credential differs from the recorded descriptor")
    sql=role_policy.provision(*role_subject(args),passwords,restore=True)
    psql(database.container_id,args.bootstrap,args.database,sql)
    return {"result":"RESTORE_ROLES_PROVISIONED_CLOSED","target_system_id":target_id,"runtime_login":False,"legacy_login":False}


def seal_roles(args):
    _,database=_db_context(args)
    sql=role_policy.seal(*role_subject(args))
    psql(database.container_id,args.bootstrap,args.database,sql)
    return {"result":"INSTALLATION_ROLES_SEALED","installer":args.installer,"login":False}


def init_ledger(args):
    path=Path(args.root)
    pub=Path(args.public_key)
    opsutil.require(os.geteuid()==0 and path.is_absolute() and path.resolve()==path and not path.exists()
                    and not any(p.is_symlink() for p in path.parents),"fresh absolute ledger path and root required")
    key=pub.read_bytes()
    opsutil.require(not pub.is_symlink() and len(key)<16384 and key.startswith(b"-----BEGIN PUBLIC KEY-----"),"invalid public key")
    path.mkdir(mode=0o750)
    os.chown(path,0,APP_UID)
    path.chmod(0o2750)
    for name,value in (("ledger-id",(secrets.token_hex(32)+"\n").encode()),("trust.pem",key)):
        child=path/name
        child.write_bytes(value)
        os.chown(child,0,APP_UID)
        child.chmod(0o640)
    opsutil.fsync_directory(path)
    return {"result":"LEDGER_INITIALIZED","ledger":observe(path)}


def register(args):
    root,database=_db_context(args)
    ledger=observe(args.ledger,root)
    file=args.file
    opsutil.require(os.geteuid()==0 and CONFIG.fullmatch(file),"invalid installed format config file")
    runtime,legacy,maint,db,schema,bootstrap=map(identifier,
        (args.runtime,args.legacy,args.maintenance,args.database,args.schema,args.bootstrap))
    opsutil.require(len({runtime,legacy,maint,bootstrap})==4,"database roles must be distinct")
    descriptor=opsutil.read_properties(root/"config/db.properties")
    opsutil.require(descriptor.get("username")==runtime and descriptor.get("schema")==schema
        and descriptor.get("url")==f"jdbc:postgresql://db:5432/{db}","format runtime differs from installation database descriptor")
    code,out,_=opsutil.run(["docker","inspect","--type","container",database.container_id],timeout=15)
    opsutil.require(code==0,"cannot inspect registered format database")
    doc=json.loads(out)[0]
    networks=doc["NetworkSettings"]["Networks"]
    opsutil.require(len(networks)==1 and doc["Id"]==database.container_id,"registered database lacks one Compose endpoint")
    endpoint=next(iter(networks.values()))
    address=ipaddress.IPv4Address(endpoint["IPAddress"])
    opsutil.require("db" in endpoint["Aliases"] and not address.is_loopback,"registered PostgreSQL bridge invalid")
    names=psql(database.container_id,bootstrap,db,"select system_identifier::text||'|'||current_setting('cluster_name')"
        "||'|'||current_setting('port') from pg_catalog.pg_control_system();").split("|")
    opsutil.require(len(names)==3 and SYSTEM_ID.fullmatch(names[0]) and CLUSTER.fullmatch(names[1]) and names[2]=="5432",
                    "set a distinct PostgreSQL cluster_name before registration")
    props=opsutil.read_properties(root/"config/install.properties")
    plan_path=root/"restore-plan.json"
    live=psql(database.container_id,bootstrap,db,f"select to_regclass('{schema}.container_deployment') is not null;")
    if live=="t":
        h,e=psql(database.container_id,bootstrap,db,f'''
             select h.host_id::text||'|'||d.deployment_epoch::text from "{schema}".wf_host_installation h
             cross join "{schema}".container_deployment d where h.singleton and d.id=1
             and d.install_operation_id='{props["install.operation"]}';''').split("|")
    else:
        opsutil.require(live=="f" and plan_path.is_file(),"database installation identity is unavailable")
        plan=opsutil.read_json(plan_path)
        ref=plan["format_source"]
        opsutil.require(plan.get("format_ledger")==ledger and names[0]!=ref["source_system_id"],
                        "restore target and external ledger differ")
        h,e=ref["host"],str(ref["deployment_epoch"]+1)
    import uuid
    opsutil.require(str(uuid.UUID(h))==h and e.isdecimal() and opsutil.is_hex64(props["install.operation"])
                    and opsutil.is_hex64(props["restore.epoch"]),"invalid observed installation identity")
    values={"ledger":MOUNT,"public-key":MOUNT+"/trust.pem","host":h,"installation":props["installation.id"],
        "deployment":props["deployment.id"],"storage":props["storage.id"],"restore-epoch":props["restore.epoch"],
        "deployment-epoch":e,"install-operation":props["install.operation"],"cluster":names[1],"port":"5432",
        "database":db,"schema":schema,"legacy-role":legacy,"maintenance-role":maint,"runtime-role":runtime,
        "system-id":names[0],"bridge-address":str(address)}
    opsutil.require(all(re.fullmatch(r"[A-Za-z0-9_:/./-]+",v) for v in values.values()),"unsafe format registry value")
    registration={"ledger":ledger,"system_id":names[0],"address":str(address),"cluster":names[1],"file":file,
                  "database":db,"schema":schema,"runtime":runtime,"legacy":legacy,"maintenance":maint}
    prior=read_registration(root)
    opsutil.require(prior is None or prior==registration,"format registration cannot be replaced")
    config=Path(ledger["root"])/file
    opsutil.require(not config.is_symlink(),"format configuration cannot be a link")
    if config.exists():
        previous=opsutil.read_properties(config)
        opsutil.require(set(previous)==set(values) and all(previous[k]==v for k,v in values.items() if k!="deployment-epoch")
                        and int(previous["deployment-epoch"])<=int(e),"format configuration is bound to another installation")
    opsutil.write_properties(config,values,list(values),mode=0o640)
    os.chown(config,0,APP_UID)
    opsutil.fsync_directory(config.parent)
    pin=root/"config"/MOUNT_PIN
    opsutil.require(not pin.is_symlink(),"installed format mount pin cannot be a link")
    identity=mount_pin(ledger)
    if pin.exists():
        opsutil.require(opsutil.read_properties(pin)==identity,"installed format mount pin differs")
    else:
        opsutil.write_properties(pin,identity,list(identity),mode=0o640)
        os.chown(pin,0,APP_UID)
        opsutil.fsync_directory(pin.parent)
    opsutil.write_json(root/REGISTRY,registration)
    opsutil.fsync_directory(root)
    return {"result":"FORMAT_COMPOSE_REGISTERED","file":file,"deployment_epoch":int(e),"system_id":names[0]}


def main():
    parser=argparse.ArgumentParser()
    sub=parser.add_subparsers(dest="command",required=True)
    init=sub.add_parser("init-ledger")
    init.add_argument("--root",required=True)
    init.add_argument("--public-key",required=True)
    for command in ("provision","provision-restore","seal-roles","register"):
        arg=sub.add_parser(command)
        for name in ("install-dir","container","project","database","bootstrap","runtime","legacy","maintenance"):
            arg.add_argument("--"+name,required=True)
        if command in ("provision","provision-restore","seal-roles"):
            arg.add_argument("--schema",required=True)
            arg.add_argument("--installer",required=True)
        if command in ("provision","provision-restore"):
            arg.add_argument("--credentials",required=True)
        if command=="register":
            for name in ("ledger","file","schema"):
                arg.add_argument("--"+name,required=True)
    args=parser.parse_args()
    try:
        result={"init-ledger":init_ledger,"provision":provision,"provision-restore":provision_restore,"seal-roles":seal_roles,"register":register}[args.command](args)
        opsutil.emit(result)
        return 0
    except (opsutil.Rejected,OSError,ValueError,TypeError,KeyError):
        # Never echo raw SQL, configuration or credentials from a failed installation command.
        import sys
        sys.stderr.write("FORMAT_COMPOSE_INSTALL_REFUSED\n")
        return 2


if __name__=="__main__":
    raise SystemExit(main())
