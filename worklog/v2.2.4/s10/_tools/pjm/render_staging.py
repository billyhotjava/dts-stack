"""Render local model helpers into self-contained SQL for platform 1107."""
from pathlib import Path
import argparse
from jinja2 import Environment, StrictUndefined
from jinja2.runtime import Macro

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1] / "datagovernance/03-modeling/pjm/dbt"
TEMPLATES = HERE / "staging-templates"

def render(template, project=PROJECT):
    env = Environment(undefined=StrictUndefined, keep_trailing_newline=True, trim_blocks=True, lstrip_blocks=True,
                      extensions=["jinja2.ext.do"])
    definitions = "\n".join(path.read_text() for path in sorted((project / "macros").glob("*.sql"))
                            if path.stem != "dts_schema_only")
    # Preserve config/ref for dbt dependency discovery, expand the project's local helpers.
    ref = lambda name: "{{ ref('" + name + "') }}"
    config = lambda **kw: "{{ config(" + ", ".join(k + "=" + repr(v) for k, v in kw.items()) + ") }}"
    env.globals.update(ref=ref, config=config)
    module = env.from_string(definitions).module
    context = {name: getattr(module, name) for name in dir(module)
               if isinstance(getattr(module, name), Macro)}
    result = env.from_string(template).render(**context)
    return "\n".join(line.rstrip() for line in result.splitlines()) + "\n"

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    for source in sorted(TEMPLATES.glob("*.sql")):
        target = PROJECT / "models/stg" / source.name
        result = render(source.read_text())
        if args.check:
            if target.read_text() != result:
                raise SystemExit("staging SQL differs from its template: " + target.name)
        else:
            target.write_text(result)
    print("Verified" if args.check else "Rendered", len(list(TEMPLATES.glob("*.sql"))), "PJM staging models")

if __name__ == "__main__":
    main()
