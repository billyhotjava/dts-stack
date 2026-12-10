import { Dropdown, type MenuProps, message } from "antd";
import { type FC, useCallback, useState } from "react";
import apiClient from "@/api/apiClient";

interface ExportMenuProps {
  executionId: string;
}

export const ExportMenu: FC<ExportMenuProps> = ({ executionId }) => {
  const [exporting, setExporting] = useState(false);
  const triggerDownload = useCallback(async (format: "csv" | "json" | "xlsx") => {
    setExporting(true);
    try {
      const blob = await apiClient.get<Blob>({
        url: `/sql/v2/executions/${executionId}/export`, params: { format }, responseType: "blob",
      });
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = `execution-${executionId.slice(0, 8)}.${format}`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1_000);
    } catch {
      void message.error("导出失败，请检查结果是否仍有效及是否有导出权限");
    } finally {
      setExporting(false);
    }
  }, [executionId]);

  const items: MenuProps["items"] = [
    { key: "csv", label: "导出 CSV" },
    { key: "xlsx", label: "导出 Excel" },
    { key: "json", label: "导出 JSON" },
  ];

  return (
    <Dropdown disabled={exporting} menu={{ items, onClick: ({ key }) => void triggerDownload(key as "csv" | "json" | "xlsx") }}>
      <button
        type="button"
        disabled={exporting}
        style={{ border: "none", background: "transparent", cursor: "pointer", color: "var(--ant-color-primary)", fontSize: 11 }}
      >
        {exporting ? "导出中…" : "导出 ▾"}
      </button>
    </Dropdown>
  );
};
