import { Button, Drawer } from "antd";
import { useMemo } from "react";
import { formatJsonText, MAX_FORMATTED_JSON_LENGTH } from "./jsonCell";

export interface JsonResultSelection {
  column: string;
  row: number;
  text: string;
}

interface Props {
  selection: JsonResultSelection | null;
  onClose: () => void;
  onCopy: (text: string) => void;
}

export function JsonResultDrawer({ selection, onClose, onCopy }: Props) {
  const text = selection?.text ?? "";
  const large = text.length > MAX_FORMATTED_JSON_LENGTH;
  const preview = useMemo(() => large ? text.slice(0, MAX_FORMATTED_JSON_LENGTH) : formatJsonText(text), [large, text]);
  const lineNumbers = useMemo(() => preview.split("\n").map((_, index) => index + 1).join("\n"), [preview]);
  const codeStyle = { margin: 0, fontSize: 13, lineHeight: "20px" };

  return (
    <Drawer
      title={selection ? `${selection.column} · 第 ${selection.row} 行` : "查看 JSON"}
      width="min(720px, 100vw)"
      open={selection !== null}
      onClose={onClose}
      extra={<Button onClick={() => onCopy(text)} disabled={!selection}>复制原文</Button>}
    >
      {large && <p>仅预览前 {MAX_FORMATTED_JSON_LENGTH.toLocaleString()} 个字符，可复制完整原文。</p>}
      <div style={{ display: "flex", gap: 12, overflowX: "auto" }}>
        <pre aria-hidden style={{ ...codeStyle, color: "var(--ant-color-text-secondary)", textAlign: "right", userSelect: "none" }}>
          {lineNumbers}
        </pre>
        <pre aria-label="JSON 内容" style={codeStyle}>{preview}</pre>
      </div>
    </Drawer>
  );
}
