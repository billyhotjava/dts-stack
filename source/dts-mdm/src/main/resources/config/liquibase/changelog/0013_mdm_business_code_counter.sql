--liquibase formatted sql

--changeset dts-mdm:0013-mdm-business-code-counter dbms:postgresql
CREATE TABLE mdm_business_code_counter (
    object_code varchar(64) PRIMARY KEY REFERENCES mdm_object_definition (object_code),
    last_serial bigint NOT NULL CHECK (last_serial BETWEEN 1 AND 999999999999999999)
);

-- Roll back the application without deleting counters for issued codes.
