--
-- PostgreSQL database dump
--

\restrict iWbD3wdUlfkJ12D2EQIAMN9mqRqdkDZhRarYxwFKb7v3dizqc5VvUYcNK1wYvL0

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
-- Name: ods_quality_nonconforming; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.ods_quality_nonconforming (
    id bigint NOT NULL,
    initiated_at text,
    resp_unit text,
    product_name text,
    ncr_desc text,
    inspected_qty text,
    nonconforming_qty text,
    matching_target text,
    project_stage text,
    project_code text,
    characteristic_class text,
    dept_contact text,
    contract_name text,
    contract_no text,
    supplier_name text,
    impact_analysis text,
    nature_assessment text,
    disposition_suggestion text,
    is_contract_deviation text,
    root_cause_analysis text,
    secondary_cause text,
    corrective_action text,
    disposition_and_implementation text,
    effectiveness_evaluation text,
    economic_loss_wan text,
    inspection_type text,
    is_closed text,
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
-- Name: TABLE ods_quality_nonconforming; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.ods_quality_nonconforming IS '不合格品记录台账（ODS原始接入表，26项业务字段全text落地）';


--
-- Name: COLUMN ods_quality_nonconforming.id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.id IS 'ODS自增主键ID';


--
-- Name: COLUMN ods_quality_nonconforming.initiated_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.initiated_at IS '发起时间：不合格品审理单发起日期或时间文本';


--
-- Name: COLUMN ods_quality_nonconforming.resp_unit; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.resp_unit IS '责任单位（部门名称）：当前以部门/科室名称承载';


--
-- Name: COLUMN ods_quality_nonconforming.product_name; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.product_name IS '产品名称';


--
-- Name: COLUMN ods_quality_nonconforming.ncr_desc; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.ncr_desc IS '不合格品情况描述';


--
-- Name: COLUMN ods_quality_nonconforming.inspected_qty; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.inspected_qty IS '送检数';


--
-- Name: COLUMN ods_quality_nonconforming.nonconforming_qty; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.nonconforming_qty IS '不合格品数量';


--
-- Name: COLUMN ods_quality_nonconforming.matching_target; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.matching_target IS '配套对象';


--
-- Name: COLUMN ods_quality_nonconforming.project_stage; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.project_stage IS '产品/项目阶段';


--
-- Name: COLUMN ods_quality_nonconforming.project_code; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.project_code IS '产品/项目代号';


--
-- Name: COLUMN ods_quality_nonconforming.characteristic_class; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.characteristic_class IS '产品特性分类（枚举：一般件、重要件）';


--
-- Name: COLUMN ods_quality_nonconforming.dept_contact; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.dept_contact IS '科室联系人';


--
-- Name: COLUMN ods_quality_nonconforming.contract_name; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.contract_name IS '合同名称';


--
-- Name: COLUMN ods_quality_nonconforming.contract_no; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.contract_no IS '合同编号';


--
-- Name: COLUMN ods_quality_nonconforming.supplier_name; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.supplier_name IS '供应商名称';


--
-- Name: COLUMN ods_quality_nonconforming.impact_analysis; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.impact_analysis IS '不合格品影响分析';


--
-- Name: COLUMN ods_quality_nonconforming.nature_assessment; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.nature_assessment IS '不合格品性质初判';


--
-- Name: COLUMN ods_quality_nonconforming.disposition_suggestion; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.disposition_suggestion IS '不合格品处置方式初步建议';


--
-- Name: COLUMN ods_quality_nonconforming.is_contract_deviation; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.is_contract_deviation IS '是否导致偏离顾客合同要求';


--
-- Name: COLUMN ods_quality_nonconforming.root_cause_analysis; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.root_cause_analysis IS '不合格品产生原因分析';


--
-- Name: COLUMN ods_quality_nonconforming.secondary_cause; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.secondary_cause IS '二级原因';


--
-- Name: COLUMN ods_quality_nonconforming.corrective_action; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.corrective_action IS '纠正措施';


--
-- Name: COLUMN ods_quality_nonconforming.disposition_and_implementation; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.disposition_and_implementation IS '不合格品处置情况及纠正措施落实情况';


--
-- Name: COLUMN ods_quality_nonconforming.effectiveness_evaluation; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.effectiveness_evaluation IS '不合格品处置情况及供方纠正和纠正措施有效性评价';


--
-- Name: COLUMN ods_quality_nonconforming.economic_loss_wan; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.economic_loss_wan IS '经济损失（万元，保留3位小数）';


--
-- Name: COLUMN ods_quality_nonconforming.inspection_type; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.inspection_type IS '检验类别（枚举：过程检验、入所检验、最终检验）';


--
-- Name: COLUMN ods_quality_nonconforming.is_closed; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming.is_closed IS '是否闭环';


--
-- Name: COLUMN ods_quality_nonconforming._dts_source_system; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_source_system IS 'DTS接入技术字段：数据来源系统';


--
-- Name: COLUMN ods_quality_nonconforming._dts_source_table; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_source_table IS 'DTS接入技术字段：来源表或来源文件名';


--
-- Name: COLUMN ods_quality_nonconforming._dts_import_time; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_import_time IS 'DTS接入技术字段：数据接入时间戳';


--
-- Name: COLUMN ods_quality_nonconforming._dts_batch_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_batch_id IS 'DTS接入技术字段：接入批次编号';


--
-- Name: COLUMN ods_quality_nonconforming._dts_execution_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_execution_id IS 'DTS接入技术字段：接入执行实例编号';


--
-- Name: COLUMN ods_quality_nonconforming._dts_task_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_task_id IS 'DTS接入技术字段：接入任务编号';


--
-- Name: COLUMN ods_quality_nonconforming._dts_source_file; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_source_file IS 'DTS接入技术字段：来源原始文件名称';


--
-- Name: COLUMN ods_quality_nonconforming._dts_source_sheet; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_source_sheet IS 'DTS接入技术字段：来源工作表名称';


--
-- Name: COLUMN ods_quality_nonconforming._dts_file_hash; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_file_hash IS 'DTS接入技术字段：来源文件SHA256校验和';


--
-- Name: COLUMN ods_quality_nonconforming._dts_row_number; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.ods_quality_nonconforming._dts_row_number IS 'DTS接入技术字段：来源文件数据行号';


--
-- Name: ods_quality_nonconforming_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.ods_quality_nonconforming ALTER COLUMN id ADD GENERATED BY DEFAULT AS IDENTITY (
    SEQUENCE NAME public.ods_quality_nonconforming_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: ods_quality_nonconforming ods_quality_nonconforming_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ods_quality_nonconforming
    ADD CONSTRAINT ods_quality_nonconforming_pkey PRIMARY KEY (id);


--
-- PostgreSQL database dump complete
--

\unrestrict iWbD3wdUlfkJ12D2EQIAMN9mqRqdkDZhRarYxwFKb7v3dizqc5VvUYcNK1wYvL0

