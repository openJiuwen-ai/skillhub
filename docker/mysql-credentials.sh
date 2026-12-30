#!/bin/bash
# Adapt the official MySQL entrypoint so bootstrap credentials stay in shell variables.
read_mysql_password() {
    local password
    password=$(< "$1") || return
    # Strip trailing LF and CRLF while preserving significant password spaces.
    while [[ "$password" == *$'\r' || "$password" == *$'\n' ]]; do
        password=${password%?}
    done
    printf '%s' "$password"
}

# The executable SQL init hook sources this file to reuse the password reader.
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    return 0
fi

set -eo pipefail
source /usr/local/bin/docker-entrypoint.sh

require_builtin_credentials() {
    [ "${SKILLHUB_MYSQL_MODE:-builtin}" = "builtin" ] \
        || mysql_error 'Built-in MySQL cannot start in external MySQL mode.'
    local file
    for file in /run/skillhub/mysql-root/password /run/skillhub/mysql-app/password; do
        [ -r "$file" ] && [ -s "$file" ] || mysql_error 'Built-in MySQL credential files are missing or empty.'
    done
}

check_pending_initialization() {
    [ ! -e "$1/.skillhub-init-pending" ] \
        || mysql_error 'SkillHub database initialization is incomplete. Restore a known-good MySQL volume.'
}

# Healthcheck runs after mysqld is PID 1. Do not use <(); bash process
# substitution forks a child that mysqld never reaps, leaking a zombie
# on every probe.
_skillhub_mysql_health_defaults=""

cleanup_mysql_health_defaults() {
    rm -f -- "${_skillhub_mysql_health_defaults:-}"
    # SIGKILL on healthcheck timeout cannot run traps; the next probe
    # removes any leftover password files from the previous attempt.
    rm -f /tmp/skillhub-mysql-client.*
    _skillhub_mysql_health_defaults=""
}

mysql_with_password_file() {
    local password_path="$1"
    shift
    local password defaults rc=0
    password="$(read_mysql_password "$password_path")"
    test -n "$password"
    defaults="$(mktemp /tmp/skillhub-mysql-client.XXXXXX)" || return
    _skillhub_mysql_health_defaults="$defaults"
    printf '[client]\npassword="%s"\n' "$password" >"$defaults"
    mysql --defaults-file="$defaults" "$@" || rc=$?
    rm -f -- "$defaults"
    _skillhub_mysql_health_defaults=""
    return "$rc"
}

if [ "$1" = "health" ]; then
    trap cleanup_mysql_health_defaults EXIT
    cleanup_mysql_health_defaults
    require_builtin_credentials
    # TCP avoids treating the temporary bootstrap server as ready.
    datadir="$(mysql_with_password_file /run/skillhub/mysql-root/password \
        --protocol=TCP --host=127.0.0.1 --user=root --batch --skip-column-names --raw \
        --execute='SELECT @@datadir')"
    test -n "$datadir"
    check_pending_initialization "$datadir"
    mysql_with_password_file /run/skillhub/mysql-app/password \
        --protocol=TCP --host=127.0.0.1 --user="$MYSQL_USER" \
        --execute='SELECT 1' >/dev/null
    exit
fi

if [[ "$1" == -* ]]; then
    set -- mysqld "$@"
fi
if [ "$1" = "mysqld" ] && ! _mysql_want_help "$@"; then
    require_builtin_credentials
    if [ "$EUID" -eq 0 ]; then
        mysql_check_config "$@"
        DATADIR="$(mysql_get_config 'datadir' "$@")"
        SOCKET="$(mysql_get_config 'socket' "$@")"
        docker_create_db_directories "$@"
        exec gosu mysql /bin/bash "$0" "$@"
    fi
fi

docker_setup_env() {
    DATADIR="$(mysql_get_config 'datadir' "$@")"
    SOCKET="$(mysql_get_config 'socket' "$@")"
    check_pending_initialization "$DATADIR"
    file_env MYSQL_ROOT_HOST '%'
    file_env MYSQL_DATABASE
    file_env MYSQL_USER

    unset MYSQL_PASSWORD MYSQL_ROOT_PASSWORD MYSQL_PWD
    MYSQL_ROOT_PASSWORD="$(read_mysql_password /run/skillhub/mysql-root/password)"
    MYSQL_PASSWORD="$(read_mysql_password /run/skillhub/mysql-app/password)"
    [ -n "$MYSQL_ROOT_PASSWORD" ] && [ -n "$MYSQL_PASSWORD" ] \
        || mysql_error 'MySQL credential files must be nonempty'
    if [ -d "$DATADIR/mysql" ]; then
        DATABASE_ALREADY_EXISTS=true
    else
        # MySQL accepts dotfiles in a fresh datadir. Persist this before its bootstrap starts.
        mkdir -p "$DATADIR"
        SKILLHUB_MYSQL_INIT_PENDING="$DATADIR/.skillhub-init-pending"
        touch "$SKILLHUB_MYSQL_INIT_PENDING"
        export SOCKET SKILLHUB_MYSQL_INIT_PENDING
    fi
}

_main "$@"
