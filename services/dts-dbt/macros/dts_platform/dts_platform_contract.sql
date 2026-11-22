{#
  Platform dbt macros. Upgrades replace this directory as a whole; business and site macros live elsewhere under macros/.
  dts-platform checks this number before every build. Raise it only when platform code and these macros change their
  interface together (a new materialization, config key or signature formula); a plain macro fix keeps the number.
#}
{% macro dts_platform_contract() %}{{ return(1) }}{% endmacro %}
