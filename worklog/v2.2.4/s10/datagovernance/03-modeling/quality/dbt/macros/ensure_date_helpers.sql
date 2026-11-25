{% macro ensure_date_helpers() %}
{% set body %}
DECLARE
  s text;
  n int;
  parts text[];
BEGIN
  IF v IS NULL THEN RETURN NULL; END IF;
  s := btrim(regexp_replace(
    regexp_replace(translate(v, '０１２３４５６７８９．／－', '0123456789./-'),
      '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
    '[\u3000\r\n\t]', ' ', 'g'));
  IF upper(s) IN ('', '#N/A','#VALUE!','#DIV/0!','#REF!','#NAME?','#NULL!','#NUM!',
      'N/A','NA','NULL','-','/','--','—') THEN RETURN NULL; END IF;
  IF s ~ '^#[A-Z/]+[!?]?$' THEN RETURN NULL; END IF;
  BEGIN
    parts := regexp_match(s, '^(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})(?:[ T].*)?$');
    IF parts IS NOT NULL THEN
      RETURN make_date(parts[1]::int, parts[2]::int, parts[3]::int);
    END IF;
    parts := regexp_match(s, '^(\d{4})年(\d{1,2})月(\d{1,2})日(?:[ T].*)?$');
    IF parts IS NOT NULL THEN
      RETURN make_date(parts[1]::int, parts[2]::int, parts[3]::int);
    END IF;
    parts := regexp_match(s, '^(\d{4})(\d{2})(\d{2})$');
    IF parts IS NOT NULL THEN
      RETURN make_date(parts[1]::int, parts[2]::int, parts[3]::int);
    END IF;
    -- Year-month deadlines use month end, before Excel serial detection.
    parts := regexp_match(s, '^(\d{4})\s*[-/.年]\s*(\d{1,2})\s*月?$');
    IF parts IS NOT NULL THEN
      IF parts[2]::int NOT BETWEEN 1 AND 12 THEN RETURN NULL; END IF;
      RETURN (make_date(parts[1]::int, parts[2]::int, 1)
        + interval '1 month' - interval '1 day')::date;
    END IF;
    IF s ~ '^\d{1,5}(\.\d+)?$' THEN
      n := split_part(s, '.', 1)::int;
      -- A business year is incomplete as a date, not a 1900s serial.
      IF n BETWEEN 1000 AND 2999 THEN RETURN NULL; END IF;
      IF n BETWEEN 1 AND 99999 THEN
        IF n <= 59 THEN RETURN date '1899-12-31' + n;
        ELSE RETURN date '1899-12-30' + n;
        END IF;
      END IF;
    END IF;
    RETURN NULL;
  EXCEPTION WHEN datetime_field_overflow OR invalid_datetime_format THEN
    RETURN NULL;
  END;
END;
{% endset %}
DO $dts_date_bootstrap$
BEGIN
  -- Most builds only validate an existing helper: do not acquire a shared lock.
  IF EXISTS (
    SELECT 1 FROM pg_catalog.pg_proc
    WHERE oid = to_regprocedure('public.dts_try_to_date(text)')
      AND prosrc = $dts_date_body$
{{ body }}
$dts_date_body$
  ) THEN
    RETURN;
  END IF;
  PERFORM pg_advisory_xact_lock(hashtext('DTS_DATE_HELPER'), hashtext('public.dts_try_to_date(text)'));
  IF NOT EXISTS (
    SELECT 1 FROM pg_catalog.pg_proc
    WHERE oid = to_regprocedure('public.dts_try_to_date(text)')
      AND prosrc = $dts_date_body$
{{ body }}
$dts_date_body$
  ) THEN
    EXECUTE $dts_date_ddl$
      CREATE OR REPLACE FUNCTION public.dts_try_to_date(v text) RETURNS date
      LANGUAGE plpgsql IMMUTABLE AS $dts_date_body$
{{ body }}
$dts_date_body$
    $dts_date_ddl$;
  END IF;
END;
$dts_date_bootstrap$;
{% endmacro %}
