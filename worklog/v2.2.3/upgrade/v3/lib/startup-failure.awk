# Why a Spring Boot start failed, from one container's `docker logs --timestamps`: the key lines of the
# first and of the last failed start. Spring reports every Liquibase failure as "Unable to start web
# server"; the reason is the failed changeset, its HALT message, lock holder, checksum or SQL error, and
# the innermost "Caused by". Prints nothing when no start failed (a killed JVM leaves no trace here).
function grab(re) { return match($0, re) ? substr($0, RSTART) : "" }
function flush() {
 if (failed) {
  text = "start failed at " when "\n"
  if (changeset) text = text changeset "\n"
  if (detail) text = text detail "\n"
  if (cause && !(detail && index(cause, detail))) text = text cause "\n"
  if (!n) first = text
  last = text; n++
 }
 failed = 0; changeset = detail = cause = ""
}
/:: Running Spring Boot |Starting [A-Za-z]+App v/ { flush() }
/Application run failed|APPLICATION FAILED TO START/ { failed = 1; when = $1 }
!changeset && match($0, /Migration failed for changeset [^ ]+/) { changeset = substr($0, RSTART, RLENGTH) }
!detail { detail = grab("Could not acquire change log lock.*|[A-Z][A-Z0-9]*_[A-Z0-9_]*(BLOCKED|UNEXPECTED|RECHECK_FAILED).*|ERROR: .*|[^ ]+ was: [^ ]+ but is now: [^ ]+") }
/Caused by: / { cause = grab("Caused by: .*") }
END {
 flush()
 if (n) printf "%s", first
 if (n > 1 && last != first) printf "(%d failed starts; the last one:)\n%s", n, last
}
