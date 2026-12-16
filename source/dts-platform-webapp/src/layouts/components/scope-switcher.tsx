import { useCallback, useEffect, useMemo, useState } from "react";
import { Modal, Select, Spin } from "antd";
import { useActiveDept, useContextActions } from "@/store/contextStore";
import deptService, { type DeptDto } from "@/api/services/deptService";

export default function ScopeSwitcher() {
  const activeDept = useActiveDept();
  const { setActiveDept, initDefaults } = useContextActions();
  const [loading, setLoading] = useState(false);
  const [options, setOptions] = useState<DeptDto[]>([]);

  useEffect(() => {
    try {
      initDefaults();
    } catch {
      // ignore init errors
    }
  }, [initDefaults]);

  useEffect(() => {
    let mounted = true;
    setLoading(true);
    deptService
      .listDepartments()
      .then((list) => {
        if (!mounted) return;
        setOptions(list || []);
      })
      .finally(() => {
        if (mounted) setLoading(false);
      });
    return () => {
      mounted = false;
    };
  }, []);

  const selectOptions = useMemo(
    () =>
      options.map((d) => ({
        value: d.code,
        label: d.nameZh || d.nameEn || d.code,
      })),
    [options],
  );

  const confirmSwitch = useCallback(async (): Promise<boolean> => {
    return new Promise((resolve) => {
      Modal.confirm({
        title: "切换部门上下文",
        content: "切换部门将影响可见的数据范围，是否继续？",
        okText: "继续",
        cancelText: "取消",
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      });
    });
  }, []);

  return (
    <div className="flex items-center gap-3">
      <div className="text-sm text-muted-foreground">部门上下文</div>
      <Select
        showSearch
        allowClear
        size="small"
        style={{ width: 240 }}
        placeholder="选择部门..."
        value={activeDept}
        notFoundContent={loading ? <Spin size="small" /> : null}
        options={selectOptions}
        filterOption={false}
        onSearch={(kw) => {
          setLoading(true);
          deptService
            .listDepartments(kw)
            .then((list) => setOptions(list || []))
            .finally(() => setLoading(false));
        }}
        onChange={async (val) => {
          const ok = await confirmSwitch();
          if (ok) setActiveDept((val as string) || undefined);
        }}
      />
    </div>
  );
}
