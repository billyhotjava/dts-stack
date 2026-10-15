import { ReloadOutlined } from "@ant-design/icons";
import { useQueryClient } from "@tanstack/react-query";
import { Button, Input, Select, Spin } from "antd";
import { type FC, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Tree, type NodeRendererProps } from "react-arborist";
import { TableContextMenu } from "./SchemaContextMenu";
import { TableDetailPopover } from "./TableDetailPopover";
import {
  useDatasourcesQuery,
  useSearchCatalogQuery,
  useSchemasQuery,
  useTablesQuery,
} from "./useSchemaTreeData";
import type { CatalogDatasource } from "../api/sqlIdeCatalog";

type TreeNode =
  | { id: string; name: string; kind: "schema"; schema: string; children?: TreeNode[] }
  | { id: string; name: string; kind: "table"; schema: string; table: string };

export interface SchemaTreeProps {
  datasourceId?: string | null;
  onDatasourceChange?: (datasource: CatalogDatasource) => void;
  /** Called when user double-clicks a table — receives "schema.table". */
  onInsertIdentifier?: (qualifiedName: string) => void;
  /** Called when context-menu item generates SQL — receives the SQL string. */
  onInsertSqlAtCursor?: (sql: string) => void;
}

export const SchemaTree: FC<SchemaTreeProps> = ({
  datasourceId,
  onDatasourceChange,
  onInsertIdentifier,
  onInsertSqlAtCursor,
}) => {
  const [dsId, setDsId] = useState<string | null>(datasourceId ?? null);
  const [filter, setFilter] = useState("");
  const [debouncedFilter, setDebouncedFilter] = useState("");
  const [treeData, setTreeData] = useState<TreeNode[]>([]);
  const queryClient = useQueryClient();
  const refreshPending = useRef(false);
  const [refreshing, setRefreshing] = useState(false);
  const [refreshError, setRefreshError] = useState(false);

  const handleRefresh = async () => {
    if (!dsId || refreshPending.current) return;
    refreshPending.current = true;
    setRefreshing(true);
    setRefreshError(false);
    try {
      await queryClient.invalidateQueries({
        predicate: ({ queryKey }) =>
          queryKey[0] === "sqlide" && queryKey[1] === "catalog" &&
          (queryKey[2] === "datasources" || queryKey[3] === dsId),
      }, { throwOnError: true });
    } catch {
      setRefreshError(true);
    } finally {
      refreshPending.current = false;
      setRefreshing(false);
    }
  };

  // B4: adaptive height via ResizeObserver
  const containerRef = useRef<HTMLDivElement | null>(null);
  const [treeHeight, setTreeHeight] = useState(500);

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      const h = entries[0]?.contentRect.height;
      if (h && h > 40) setTreeHeight(Math.floor(h));
    });
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  // B6: debounce search filter at 300 ms
  useEffect(() => {
    const id = setTimeout(() => setDebouncedFilter(filter), 300);
    return () => clearTimeout(id);
  }, [filter]);

  const { data: datasources } = useDatasourcesQuery();
  const { data: schemas, isLoading: schemasLoading } = useSchemasQuery(dsId);

  useEffect(() => {
    setDsId(datasourceId ?? null);
  }, [datasourceId]);

  // B6: search mode when debounced filter has >= 2 chars
  const isSearchMode = debouncedFilter.length >= 2;
  const { data: searchHits, isFetching: searchFetching } = useSearchCatalogQuery(
    dsId,
    debouncedFilter,
  );

  // Default-pick first datasource and report it to the active SQL tab so
  // execution, completion and saving all use the same database context.
  useEffect(() => {
    if (!datasources || datasources.length === 0) return;
    if (dsId && datasources.some((datasource) => datasource.id === dsId)) return;
    const first = datasources[0];
    setDsId(first.id);
    onDatasourceChange?.(first);
  }, [dsId, datasources, onDatasourceChange]);

  const handleDatasourceChange = useCallback(
    (nextId: string) => {
      setDsId(nextId);
      const datasource = datasources?.find((item) => item.id === nextId);
      if (datasource) onDatasourceChange?.(datasource);
    },
    [datasources, onDatasourceChange],
  );

  // B1: build treeData from schemas into controlled state; reset when dsId or schemas change
  useEffect(() => {
    if (!schemas) {
      setTreeData([]);
      return;
    }
    setTreeData(
      schemas.map((s) => ({
        id: `schema:${s.name}`,
        name: s.name,
        kind: "schema" as const,
        schema: s.name,
        children: [],
      })),
    );
  }, [schemas]);

  // B6: when in search mode, replace treeData with search results
  const searchTreeData: TreeNode[] = useMemo(() => {
    if (!searchHits) return [];
    // Group hits by schema.table
    const byTable = new Map<string, TreeNode>();
    for (const hit of searchHits) {
      const tableId = `table:${hit.schema}.${hit.table}`;
      if (!byTable.has(tableId)) {
        byTable.set(tableId, {
          id: tableId,
          name: hit.table,
          kind: "table",
          schema: hit.schema,
          table: hit.table,
        });
      }
    }
    return Array.from(byTable.values());
  }, [searchHits]);

  // Replace changed branches after a refresh; keep identical (including empty) branches stable.
  const onTablesLoaded = useCallback((schema: string, tables: TreeNode[]) => {
    setTreeData((prev) => {
      let changed = false;
      const next = prev.map((node) => {
        if (node.kind !== "schema" || node.schema !== schema) return node;
        const children = node.children ?? [];
        if (children.length === tables.length && children.every((child, index) => child.id === tables[index].id)) {
          return node;
        }
        changed = true;
        return { ...node, children: tables };
      });
      return changed ? next : prev;
    });
  }, []);

  const displayData = isSearchMode ? searchTreeData : treeData;
  const isLoading = schemasLoading || (isSearchMode && searchFetching);

  return (
    <div style={{ display: "flex", flexDirection: "column", height: "100%" }}>
      <div style={{ padding: "8px 12px", display: "flex", flexDirection: "column", gap: 6 }}>
        <Select
          size="small"
          value={dsId ?? undefined}
          onChange={handleDatasourceChange}
          options={(datasources ?? []).map((d) => ({ value: d.id, label: d.label }))}
          style={{ width: "100%" }}
          placeholder="选择数据源"
        />
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={refreshing}
          disabled={!dsId || refreshing}
          onClick={handleRefresh}
        >
          刷新库表
        </Button>
        {refreshError ? <div role="alert" style={{ fontSize: 12, color: "var(--ant-color-error)" }}>库表刷新失败，请重试。</div> : null}
        <Input
          size="small"
          placeholder="搜索表/列…"
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
          allowClear
        />
      </div>
      {/* B4: the flex-1 div is the target for ResizeObserver */}
      <div ref={containerRef} style={{ flex: 1, minHeight: 0, padding: "0 4px" }}>
        {isLoading ? (
          <div style={{ textAlign: "center", padding: 20 }}><Spin /></div>
        ) : displayData.length === 0 ? (
          // B5: empty-state messages
          <div style={{ textAlign: "center", padding: 20, fontSize: 12, color: "var(--ant-color-text-tertiary)" }}>
            {isSearchMode ? "无匹配结果" : !schemasLoading && schemas ? "暂无 schema" : null}
          </div>
        ) : (
          <Tree<TreeNode>
            data={displayData}
            openByDefault={false}
            width="100%"
            height={treeHeight}
            indent={16}
            rowHeight={26}
            disableMultiSelection
          >
            {(nodeProps: NodeRendererProps<TreeNode>) => (
              <SchemaTreeRow
                {...nodeProps}
                dsId={dsId ?? ""}
                onInsertIdentifier={onInsertIdentifier}
                onInsertSqlAtCursor={onInsertSqlAtCursor}
                onTablesLoaded={onTablesLoaded}
              />
            )}
          </Tree>
        )}
      </div>
    </div>
  );
};

interface RowProps extends NodeRendererProps<TreeNode> {
  dsId: string;
  onInsertIdentifier?: (qualifiedName: string) => void;
  onInsertSqlAtCursor?: (sql: string) => void;
  onTablesLoaded: (schema: string, tables: TreeNode[]) => void;
}

const SchemaTreeRow: FC<RowProps> = ({
  node,
  style,
  dragHandle,
  dsId,
  onInsertIdentifier,
  onInsertSqlAtCursor,
  onTablesLoaded,
}) => {
  return (
    <div ref={dragHandle} style={{ ...style, display: "flex", alignItems: "center", paddingLeft: 4, overflow: "hidden", minWidth: 0 }}>
      <span
        onClick={() => node.toggle()}
        style={{ cursor: "pointer", width: 14, fontSize: 10, color: "var(--ant-color-text-tertiary)" }}
      >
        {node.isInternal ? (node.isOpen ? "▾" : "▸") : ""}
      </span>
      {node.data.kind === "schema" ? (
        <SchemaRow
          node={node}
          dsId={dsId}
          onInsertIdentifier={onInsertIdentifier}
          onInsertSqlAtCursor={onInsertSqlAtCursor}
          onTablesLoaded={onTablesLoaded}
        />
      ) : (() => {
        const d = node.data as Extract<TreeNode, { kind: "table" }>;
        return (
          <TableContextMenu
            dsId={dsId}
            schema={d.schema}
            table={d.table}
            onInsertSqlAtCursor={(sql) => onInsertSqlAtCursor?.(sql)}
          >
            <TableDetailPopover dsId={dsId} schema={d.schema} table={d.table}>
              <span
                title={`${d.schema}.${d.table}`}
                style={{ fontSize: 12, color: "var(--ant-color-text)", cursor: "pointer", userSelect: "none", flex: 1, minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}
                onDoubleClick={() => onInsertIdentifier?.(`${d.schema}.${d.table}`)}
              >
                📄 {d.name}
              </span>
            </TableDetailPopover>
          </TableContextMenu>
        );
      })()}
    </div>
  );
};

const SchemaRow: FC<{
  node: NodeRendererProps<TreeNode>["node"];
  dsId: string;
  onInsertIdentifier?: (qualifiedName: string) => void;
  onInsertSqlAtCursor?: (sql: string) => void;
  onTablesLoaded: (schema: string, tables: TreeNode[]) => void;
}> = ({ node, dsId, onTablesLoaded }) => {
  const schemaData = node.data as Extract<TreeNode, { kind: "schema" }>;

  const { data: tables } = useTablesQuery(
    node.isOpen ? dsId : null,
    node.isOpen ? schemaData.schema : null,
  );

  // Keep expanded branches in sync with the latest catalog response.
  useEffect(() => {
    if (node.isOpen && tables) {
      const childNodes: TreeNode[] = tables.map((t) => ({
        id: `table:${schemaData.schema}.${t.name}`,
        name: t.name,
        kind: "table" as const,
        schema: schemaData.schema,
        table: t.name,
      }));
      onTablesLoaded(schemaData.schema, childNodes);
    }
  }, [node.isOpen, tables, schemaData.schema, onTablesLoaded]);

  // UX fix (2026-04-16): clicking the schema name itself toggles expansion.
  // Previously only the tiny ▸/▾ chevron toggled, which was hard to hit.
  return (
    <span
      onClick={() => node.toggle()}
      title={node.data.name}
      style={{
        fontSize: 12,
        color: "var(--ant-color-text)",
        userSelect: "none",
        cursor: "pointer",
        flex: 1,
        minWidth: 0,
        overflow: "hidden",
        textOverflow: "ellipsis",
        whiteSpace: "nowrap",
      }}
    >
      📁 {node.data.name}
    </span>
  );
};
