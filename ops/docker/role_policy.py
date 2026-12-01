"""Generate installation-only SQL for one dedicated PostgreSQL 18 database."""
import re

from install.layout import release_schema_version

PROTECTED=("wf_projection_format_gate","wf_projection_format_receipt","wf_projection_eligibility_audit")


def ident(value):
    if not isinstance(value,str) or not re.fullmatch(r"[a-z][a-z0-9_]{0,62}",value) or value.startswith("pg_"):
        raise ValueError("invalid dedicated PostgreSQL identifier")
    return value


def provision(db,schema,bootstrap,runtime,legacy,maintenance,installer,passwords,*,restore=False):
    db,schema,bootstrap,runtime,legacy,maintenance,installer=map(ident,(db,schema,bootstrap,runtime,legacy,maintenance,installer))
    roles=(runtime,legacy,maintenance,installer)
    if len({bootstrap,*roles})!=5 or set(passwords)!=set(roles):
        raise ValueError("distinct provision roles required")
    if not all(isinstance(v,str) and re.fullmatch(r"[A-Za-z0-9_-]{24,128}",v) for v in passwords.values()):
        raise ValueError("invalid private role credential")
    statements=[]
    for role in roles:
        login = "nologin" if restore and role != maintenance else "login"
        credential = "null" if restore and role == installer else f"'{passwords[role]}'"
        statements.append(f'create role "{role}" {login} noinherit nosuperuser nocreaterole nocreatedb noreplication nobypassrls password {credential};')
    sql="\n".join(statements)
    access = f'grant connect on database "{db}" to "{maintenance}";'
    if not restore:
        access = f"""grant connect on database "{db}" to "{runtime}","{maintenance}","{legacy}","{installer}";
create schema "{schema}" authorization "{installer}";
revoke all on schema "{schema}" from public;
grant usage on schema "{schema}" to "{runtime}","{legacy}","{maintenance}";"""
    return f"""begin;
set local log_min_error_statement='panic';
set local log_statement='none';
do $guard$
begin
    if current_database()<>'{db}' or session_user<>'{bootstrap}'
       or not exists (select 1 from pg_catalog.pg_database where datname='{db}' and datdba='{bootstrap}'::regrole)
    then raise exception 'NUL_BOOTSTRAP_DATABASE_OWNER_REQUIRED'; end if;
end
$guard$;
{sql}
revoke all on database "{db}" from public;
{access}
grant execute on function pg_catalog.pg_control_system() to "{runtime}","{maintenance}";
commit;
"""


def seal(db,schema,bootstrap,runtime,legacy,maintenance,installer,*,helper=True,restored=None):
    db,schema,bootstrap,runtime,legacy,maintenance,installer=map(ident,(db,schema,bootstrap,runtime,legacy,maintenance,installer))
    if len({bootstrap,runtime,legacy,maintenance,installer})!=5:
        raise ValueError("distinct provision roles required")
    excluded=",".join("'"+x+"'" for x in (*PROTECTED,"flyway_schema_history"))
    maintenance_read=("container_deployment","container_maintenance","container_proof_consumption","wf_host_installation",
        "wf_event","wf_outbox","wf_queue_slot","wf_workflow",*PROTECTED)
    objects=",".join(f'"{schema}"."{x}"' for x in maintenance_read)
    data_guard=f'''or (select max(version::integer) from "{schema}".flyway_schema_history where success) is distinct from {release_schema_version()}
       or exists (select 1 from "{schema}".flyway_schema_history where not success)
       or not exists (select 1 from "{schema}".container_deployment where id=1)
       or not exists (select 1 from "{schema}".wf_projection_format_gate where singleton and writer_epoch=1 and not bytes_may_exist)'''
    closed = ""
    if restored is not None:
        # Restored relation contents are queried only by their ordinary owner before this bootstrap DDL.
        data_guard=""
        closed=f'''or exists(select 1 from pg_catalog.pg_roles where rolname in ('{runtime}','{legacy}','{installer}') and rolcanlogin)
       or has_database_privilege('{runtime}',current_database(),'CONNECT')
       or has_database_privilege('{installer}',current_database(),'CREATE')'''
    sql=f"""begin;
set local search_path=pg_catalog,pg_temp;
do $guard$
begin
    if current_database()<>'{db}' or session_user<>'{bootstrap}'
       or not exists (select 1 from pg_catalog.pg_database where datname='{db}' and datdba='{bootstrap}'::regrole)
       or not exists (select 1 from pg_catalog.pg_namespace where nspname='{schema}' and nspowner='{installer}'::regrole)
       or (select count(*) from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
           where n.nspname='{schema}' and c.relname in ('wf_projection_format_gate','wf_projection_format_receipt',
               'wf_projection_eligibility_audit') and c.relowner='{installer}'::regrole)<>3
       {data_guard}
       {closed}
       or exists (select 1 from pg_catalog.pg_stat_activity where usename in ('{runtime}','{maintenance}','{legacy}','{installer}'))
       or exists (select 1 from pg_catalog.pg_auth_members
                  where roleid in ('{runtime}'::regrole,'{maintenance}'::regrole,'{legacy}'::regrole,'{installer}'::regrole)
                     or member in ('{runtime}'::regrole,'{maintenance}'::regrole,'{legacy}'::regrole,'{installer}'::regrole))
       or exists (select 1 from pg_catalog.pg_roles where rolname in ('{runtime}','{maintenance}','{legacy}','{installer}')
                  and (rolsuper or rolcreaterole or rolcreatedb or rolreplication or rolbypassrls))
    then raise exception 'NUL_FRESH_INSTALL_REQUIRED'; end if;
end
$guard$;
revoke all on all tables in schema "{schema}" from public;
revoke all on all functions in schema "{schema}" from public;
grant select on all tables in schema "{schema}" to "{runtime}";
grant usage,select on all sequences in schema "{schema}" to "{runtime}";
grant execute on all functions in schema "{schema}" to "{runtime}";
do $rights$
declare t record;
begin
    for t in select relname from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
             where n.nspname='{schema}' and c.relkind in ('r','p') and c.relname not in ({excluded})
    loop execute pg_catalog.format('grant insert, update, delete on %I.%I to %I','{schema}',t.relname,'{runtime}'); end loop;
end
$rights$;
grant select on "{schema}".wf_event to "{legacy}";
grant select on {objects} to "{maintenance}";
grant update (state,writer_epoch,receipt_id,bytes_may_exist,reader_floor,updated_at)
    on "{schema}".wf_projection_format_gate to "{maintenance}";
grant insert on "{schema}".wf_projection_format_receipt,"{schema}".wf_projection_eligibility_audit to "{maintenance}";
alter role "{installer}" nologin password null;
revoke connect on database "{db}" from "{installer}";
"""
    if restored is not None:
        # Imported function bodies never acquire bootstrap authority.
        sql+=f'''drop function "{schema}".wf_nul_legacy_inventory();
drop function "{schema}".wf_nul_fence_legacy_login(text);
revoke all on schema "{schema}" from public;
grant usage on schema "{schema}" to "{runtime}","{legacy}","{maintenance}";
grant connect on database "{db}" to "{runtime}";
alter role "{runtime}" login;
'''
    if helper:
        sql+=f"""
create function "{schema}".wf_nul_legacy_inventory()
returns table(usename name,datname name,application_name text,client_addr inet,client_port integer)
language plpgsql stable security definer set search_path=pg_catalog,pg_temp as $inventory$
begin
    if session_user<>'{maintenance}' or current_database()<>'{db}' then
        raise insufficient_privilege using message='NUL_MAINTENANCE_IDENTITY_REQUIRED';
    end if;
    return query select s.usename,s.datname,s.application_name,s.client_addr,s.client_port
        from pg_catalog.pg_stat_activity s where s.usename='{legacy}' and s.datname='{db}';
end
$inventory$;
create function "{schema}".wf_nul_fence_legacy_login(expected text)
returns boolean language plpgsql volatile security definer set search_path=pg_catalog,pg_temp as $fence$
begin
    if session_user<>'{maintenance}' or current_database()<>'{db}' or expected is distinct from '{legacy}' then
        raise insufficient_privilege using message='NUL_MAINTENANCE_LEGACY_SCOPE_REQUIRED';
    end if;
    if not exists(select 1 from pg_catalog.pg_roles r where r.rolname='{legacy}'
                  and not (r.rolsuper or r.rolcreaterole or r.rolcreatedb or r.rolreplication or r.rolbypassrls)
                  and not exists(select 1 from pg_catalog.pg_auth_members m where r.oid in (m.member,m.roleid)))
       or exists(select 1 from pg_catalog.pg_stat_activity s where s.usename='{legacy}') then
        raise insufficient_privilege using message='NUL_LEGACY_NOT_DRAINED_OR_UNSAFE';
    end if;
    alter role "{legacy}" nologin;
    return not exists(select 1 from pg_catalog.pg_roles r where r.rolname='{legacy}' and r.rolcanlogin);
end
$fence$;
revoke all on function "{schema}".wf_nul_legacy_inventory(),"{schema}".wf_nul_fence_legacy_login(text) from public;
grant execute on function "{schema}".wf_nul_legacy_inventory(),"{schema}".wf_nul_fence_legacy_login(text) to "{maintenance}";
"""
    return sql+"commit;\n"
