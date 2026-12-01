"""Installation authority for the frozen/empty database operation paths."""
from contextlib import contextmanager

import opsutil
import role_policy


FIELD = "offline_role_policy"


def policy(bootstrap, installer):
    try:
        role_policy.ident(bootstrap)
        role_policy.ident(installer)
    except ValueError as failure:
        raise opsutil.Rejected("offline database role identifier is invalid") from failure
    opsutil.require(bootstrap != installer, "offline database identities must be distinct")
    return {"version": 1, "bootstrap": bootstrap, "installer": installer}


def from_manifest(manifest):
    saved = manifest.get(FIELD)
    if saved is None:
        return None
    opsutil.require(isinstance(saved, dict) and set(saved) == {"version", "bootstrap", "installer"}
                    and saved["version"] == 1 and "format_ledger" in manifest
                    and "offline_evidence" in manifest, "offline database policy is invalid")
    p = policy(saved["bootstrap"], saved["installer"])
    opsutil.require(manifest["pg"]["user"] not in (p["bootstrap"], p["installer"]),
                    "offline and runtime database identities must be distinct")
    opsutil.require(manifest["offline_evidence"]["database"].get("effective_lock_role")==p["installer"],
                    "offline installer differs from the source lock identity")
    return p


def validate_database(container, database, schema, subject, p, *, empty=False, reentry=False, run=opsutil.run):
    """Bind roles to the verified installation database before doing privileged role DDL."""
    import format_compose
    boot, owner = p["bootstrap"], p["installer"]
    runtime, legacy, maintenance = (role_policy.ident(subject[name]) for name in ("runtime", "legacy", "maintenance"))
    opsutil.require(len({boot, owner, runtime, legacy, maintenance}) == 5, "offline roles overlap installation roles")
    baseline = "" if reentry else f"and not ow.rolcanlogin and not has_database_privilege(ow.oid,current_database(),'CONNECT') and not has_database_privilege(ow.oid,current_database(),'CREATE')"
    layout = (f"and not rr.rolcanlogin and not lg.rolcanlogin and not has_database_privilege(rr.oid,current_database(),'CONNECT')"
              if empty else f"and exists(select 1 from pg_namespace where nspname='{schema}' and nspowner=ow.oid)")
    if reentry:
        layout=""
    transport = (f"and not exists(select 1 from pg_hba_file_rules where error is not null or (type like 'host%' and auth_method not in ('scram-sha-256','reject'))) "
                 f"and not exists(select 1 from pg_stat_activity where usename in ('{runtime}','{legacy}','{maintenance}'))") if empty else ""
    result = format_compose.psql(container, boot, database, f"""
select exists(select 1 from pg_catalog.pg_database d cross join pg_catalog.pg_authid ow
 cross join pg_catalog.pg_authid rr cross join pg_catalog.pg_authid lg cross join pg_catalog.pg_authid mm
 where d.datname=current_database() and pg_get_userbyid(d.datdba)=session_user and session_user='{boot}'
 and ow.rolname='{owner}' and rr.rolname='{runtime}' and lg.rolname='{legacy}' and mm.rolname='{maintenance}'
 and ow.rolpassword is null and not (ow.rolsuper or ow.rolcreaterole or ow.rolcreatedb or ow.rolreplication or ow.rolbypassrls)
 and not exists(select 1 from pg_auth_members m where ow.oid in (m.member,m.roleid))
 and not has_database_privilege(rr.oid,current_database(),'CREATE')
 and not exists(select 1 from pg_stat_activity where usename='{owner}')
 {baseline} {layout} {transport});
""", run=run)
    opsutil.require(result == "t", "offline installation identity or active database role differs")


def target_closed(container, database, p, *, run=opsutil.run):
    import format_compose
    owner=p["installer"]
    format_compose.psql(container,p["bootstrap"],database,
        f'begin; alter role "{owner}" nologin password null; revoke connect,create on database "{database}" from "{owner}"; commit;',run=run)


def reseal_if_open(container, database, p, *, run=opsutil.run):
    import format_compose
    owner=p["installer"]
    open_role=format_compose.psql(container,p["bootstrap"],database,
        f"select rolcanlogin or has_database_privilege(oid,current_database(),'CONNECT') or has_database_privilege(oid,current_database(),'CREATE') from pg_roles where rolname='{owner}';",run=run)
    opsutil.require(open_role in ("t","f"),"offline installation role is absent")
    if open_role=="t":
        target_closed(container,database,p,run=run)


@contextmanager
def target_ddl(container, database, p, *, run=opsutil.run):
    """Only the verified local pg_restore and deployment update use this ordinary SQL login."""
    import format_compose
    owner=p["installer"]
    try:
        format_compose.psql(container,p["bootstrap"],database,
            f'begin; grant connect,create on database "{database}" to "{owner}"; alter role "{owner}" login password null; commit;',run=run)
        code,_,_=run(["docker","exec",container,"psql","-w","-h","127.0.0.1","-U",owner,"-d",database,"-Atc","select current_user"],timeout=15)
        opsutil.require(code!=0,"offline installer unexpectedly admits a TCP connection")
        yield owner
    finally:
        target_closed(container,database,p,run=run)
