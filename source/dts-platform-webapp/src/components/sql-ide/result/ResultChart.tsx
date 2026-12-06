import { useQuery } from "@tanstack/react-query";
import { Empty, Select, Spin } from "antd";
import EChartsReact from "echarts-for-react";
import { type FC, useMemo, useState } from "react";
import { getExecutionMeta, getExecutionPage } from "../api/sqlIdeExecution";
import { isJsonColumn } from "./jsonCell";
import {
  type ChartConfig,
  type ChartType,
  buildEChartsOption,
  recommendChart,
} from "./chartConfig";

export interface ResultChartProps {
  executionId: string;
}

const CHART_TYPE_OPTIONS: Array<{ value: ChartType; label: string }> = [
  { value: "bar", label: "柱状图" },
  { value: "line", label: "折线图" },
  { value: "area", label: "面积图" },
  { value: "pie", label: "饼图" },
  { value: "scatter", label: "散点图" },
];

export const ResultChart: FC<ResultChartProps> = ({ executionId }) => {
  const { data: meta, isLoading: metaLoading } = useQuery({
    queryKey: ["sqlide", "execution", "meta", executionId],
    queryFn: () => getExecutionMeta(executionId),
    staleTime: 60_000,
  });
  const { data: page, isLoading: pageLoading } = useQuery({
    queryKey: ["sqlide", "execution", "chart-page", executionId],
    queryFn: () => getExecutionPage(executionId, 1, 5000),
    enabled: !!meta,
    staleTime: 60_000,
  });

  const columns = useMemo(() => (page?.columns ?? meta?.columns ?? []).filter((c) => !isJsonColumn(c.dataType)), [meta, page]);
  const initial = useMemo(() => (columns.length > 0 ? recommendChart(columns) : null), [columns]);
  const [config, setConfig] = useState<ChartConfig | null>(null);
  const effectiveConfig = config && [config.xAxis, ...config.yAxis].every((name) => columns.some((c) => c.name === name))
    ? config : initial;

  // All hooks MUST run on every render — keep them above early returns.
  // Rules of Hooks violation otherwise ("Rendered more hooks than during previous render").
  const option = useMemo(
    () => (effectiveConfig && page ? buildEChartsOption(effectiveConfig, page.rows) : null),
    [effectiveConfig, page],
  );
  const colOptions = useMemo(
    () => columns.map((c) => ({ value: c.name, label: c.name })),
    [columns],
  );

  if (metaLoading || pageLoading) {
    return (
      <div style={{ padding: 24, textAlign: "center" }}>
        <Spin />
      </div>
    );
  }
  if (!meta || !page || meta.columns.length === 0) {
    return <Empty description="无数据" />;
  }
  if (columns.length === 0) return <Empty description="请在 SQL 中提取 JSON 子字段后绘图" />;
  if (!effectiveConfig || !option) return <Empty description="正在准备图表配置" />;

  return (
    <div style={{ display: "flex", height: "100%" }}>
      <div style={{ flex: 1, minWidth: 0, padding: 8 }}>
        <EChartsReact
          option={option}
          style={{ height: "100%", minHeight: 240 }}
          notMerge
          lazyUpdate
        />
      </div>
      <div
        style={{
          width: 220,
          padding: "8px 12px",
          borderLeft: "1px solid var(--ant-color-border-secondary)",
          overflow: "auto",
        }}
      >
        <div style={{ marginBottom: 8 }}>
          <div
            style={{ fontSize: 11, color: "var(--ant-color-text-secondary)", marginBottom: 4 }}
          >
            图表类型
          </div>
          <Select
            size="small"
            style={{ width: "100%" }}
            value={effectiveConfig.type}
            options={CHART_TYPE_OPTIONS}
            onChange={(v) => setConfig({ ...effectiveConfig, type: v })}
          />
        </div>
        <div style={{ marginBottom: 8 }}>
          <div
            style={{ fontSize: 11, color: "var(--ant-color-text-secondary)", marginBottom: 4 }}
          >
            X 轴
          </div>
          <Select
            size="small"
            style={{ width: "100%" }}
            value={effectiveConfig.xAxis}
            options={colOptions}
            onChange={(v) => setConfig({ ...effectiveConfig, xAxis: v })}
          />
        </div>
        <div style={{ marginBottom: 8 }}>
          <div
            style={{ fontSize: 11, color: "var(--ant-color-text-secondary)", marginBottom: 4 }}
          >
            Y 轴
          </div>
          <Select
            size="small"
            style={{ width: "100%" }}
            mode="multiple"
            value={effectiveConfig.yAxis}
            options={colOptions}
            onChange={(v) => setConfig({ ...effectiveConfig, yAxis: v })}
          />
        </div>
      </div>
    </div>
  );
};
