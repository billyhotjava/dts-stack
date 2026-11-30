--
-- PostgreSQL database dump
--

\restrict aneyaldGyCtSnZtcXHupAK28oybLboSmdPwdddGBrQxaRW2t7v5ps6Gbfd8hpTE

-- Dumped from database version 17.6 (Debian 17.6-2.pgdg13+1)
-- Dumped by pg_dump version 17.6 (Debian 17.6-2.pgdg13+1)

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET transaction_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: ods_quality_goal; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.ods_quality_goal (
    id bigint NOT NULL,
    goal_name text,
    goal_content text,
    department_name text,
    frequency_raw text,
    q1_status text,
    q2_status text,
    q3_status text,
    q4_status text,
    fy_status text,
    goal_level text,
    report_year text,
    _dts_source_system character varying(200),
    _dts_source_table character varying(300),
    _dts_import_time timestamp without time zone DEFAULT now(),
    _dts_batch_id character varying(128),
    _dts_execution_id character varying(128),
    _dts_task_id character varying(64),
    _dts_source_file character varying(500),
    _dts_source_sheet character varying(200),
    _dts_file_hash character varying(128),
    _dts_row_number integer
);


--
-- Name: TABLE ods_quality_goal; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.ods_quality_goal IS '质量目标台账，保留年度全量批次';


--
-- Name: COLUMN ods_quality_goal.id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.id IS 'ODS自增主键ID';


--
-- Name: COLUMN ods_quality_goal.goal_name; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.goal_name IS '质量目标';


--
-- Name: COLUMN ods_quality_goal.goal_content; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.goal_content IS '主要内容';


--
-- Name: COLUMN ods_quality_goal.department_name; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.department_name IS '部门';


--
-- Name: COLUMN ods_quality_goal.frequency_raw; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.frequency_raw IS '检查频次';


--
-- Name: COLUMN ods_quality_goal.q1_status; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.q1_status IS '第一季度';


--
-- Name: COLUMN ods_quality_goal.q2_status; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.q2_status IS '第二季度';


--
-- Name: COLUMN ods_quality_goal.q3_status; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.q3_status IS '第三季度';


--
-- Name: COLUMN ods_quality_goal.q4_status; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.q4_status IS '第四季度';


--
-- Name: COLUMN ods_quality_goal.fy_status; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.fy_status IS '全年';


--
-- Name: COLUMN ods_quality_goal.goal_level; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.goal_level IS '质量目标类型';


--
-- Name: COLUMN ods_quality_goal.report_year; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal.report_year IS '业务年度，四位数字，在导入模板 K 列填写';


--
-- Name: COLUMN ods_quality_goal._dts_source_system; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_source_system IS 'DTS接入技术字段：数据来源系统';


--
-- Name: COLUMN ods_quality_goal._dts_source_table; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_source_table IS 'DTS接入技术字段：来源表或来源文件名';


--
-- Name: COLUMN ods_quality_goal._dts_import_time; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_import_time IS 'DTS接入技术字段：数据接入时间戳';


--
-- Name: COLUMN ods_quality_goal._dts_batch_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_batch_id IS 'DTS接入技术字段：接入批次编号';


--
-- Name: COLUMN ods_quality_goal._dts_execution_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_execution_id IS 'DTS接入技术字段：接入执行实例编号';


--
-- Name: COLUMN ods_quality_goal._dts_task_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_task_id IS 'DTS接入技术字段：接入任务编号';


--
-- Name: COLUMN ods_quality_goal._dts_source_file; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_source_file IS 'DTS接入技术字段：来源原始文件名称';


--
-- Name: COLUMN ods_quality_goal._dts_source_sheet; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_source_sheet IS 'DTS接入技术字段：来源工作表名称';


--
-- Name: COLUMN ods_quality_goal._dts_file_hash; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_file_hash IS 'DTS接入技术字段：来源文件SHA256校验和';


--
-- Name: COLUMN ods_quality_goal._dts_row_number; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_goal._dts_row_number IS 'DTS接入技术字段：来源文件数据行号';


--
-- Name: ods_quality_goal_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.ods_quality_goal ALTER COLUMN id ADD GENERATED BY DEFAULT AS IDENTITY (
    SEQUENCE NAME public.ods_quality_goal_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: ods_quality_goal ods_quality_goal_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ods_quality_goal
    ADD CONSTRAINT ods_quality_goal_pkey PRIMARY KEY (id);


--
-- PostgreSQL database dump complete
--

\unrestrict aneyaldGyCtSnZtcXHupAK28oybLboSmdPwdddGBrQxaRW2t7v5ps6Gbfd8hpTE

