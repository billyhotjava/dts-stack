import { type FC } from "react";

export const CopilotSlot: FC = () => (
  <div
    data-testid="sqlide-copilot-slot"
    style={{
      padding: 24,
      color: "var(--ant-color-text-secondary)",
      textAlign: "center",
    }}
  >
    <div style={{ fontSize: 32, marginBottom: 12 }}>🤖</div>
    <div style={{ fontWeight: 600, marginBottom: 8, color: "var(--ant-color-text)" }}>
      SQL Copilot
    </div>
    <div>敬请期待</div>
  </div>
);
