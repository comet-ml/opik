import React, { useMemo, useState } from "react";
import flatMap from "lodash/flatMap";
import get from "lodash/get";
import uniq from "lodash/uniq";
import md5 from "md5";
import { FoldVertical, UnfoldVertical } from "lucide-react";

import useRulesLogsList from "@/api/automations/useRulesLogsList";
import NoData from "@/shared/NoData/NoData";
import { Button } from "@/ui/button";
import PageBodyStickyContainer from "@/shared/PageBodyStickyContainer/PageBodyStickyContainer";
import PageBodyStickyTableWrapper from "@/v2/layout/PageBodyStickyTableWrapper/PageBodyStickyTableWrapper";
import DataTable from "@/shared/DataTable/DataTable";
import DataTableNoData from "@/shared/DataTableNoData/DataTableNoData";
import ExpandableTextCell from "@/shared/DataTableCells/ExpandableTextCell";
import IdCell from "@/shared/DataTableCells/IdCell";
import RefreshButton from "@/shared/RefreshButton/RefreshButton";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { COLUMN_TYPE, ColumnData } from "@/types/shared";
import {
  EvaluatorRuleLogItem,
  EvaluatorRuleLogItemWithId,
} from "@/types/automations";
import { convertColumnDataToColumn } from "@/lib/table";
import useLocalStorageState from "use-local-storage-state";
import TimeCell from "@/shared/DataTableCells/TimeCell";

const generateEvaluatorRuleLogItemKey = (
  item: EvaluatorRuleLogItem,
): string => {
  const messageHash = md5(item.message);
  return `${item.timestamp}-${item.level}-${messageHash}`;
};

const BASE_COLUMNS: ColumnData<EvaluatorRuleLogItemWithId>[] = [
  {
    id: "timestamp",
    label: "Timestamp",
    type: COLUMN_TYPE.time,
    cell: TimeCell as never,
    customMeta: {
      timeMode: "absolute",
    },
    size: 180,
  },
  {
    id: "level",
    label: "Level",
    type: COLUMN_TYPE.string,
    size: 80,
  },
];

const COLUMNS_WIDTH_KEY = "automation-logs-columns-width";

type RuleLogsProps = {
  ruleId: string;
  traceId?: string;
  title?: string;
};

const RuleLogs: React.FC<RuleLogsProps> = ({ ruleId, traceId, title }) => {
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const [columnsWidth, setColumnsWidth] = useLocalStorageState<
    Record<string, number>
  >(COLUMNS_WIDTH_KEY, {
    defaultValue: {},
  });

  const { data, isPending, isError, isPlaceholderData, isFetching, refetch } =
    useRulesLogsList({ ruleId, traceId });

  const { rows, markerKeys } = useMemo(() => {
    const rawRows =
      data?.content.sort((a, b) => b.timestamp.localeCompare(a.timestamp)) ??
      [];

    const sortedRowsWithId: EvaluatorRuleLogItemWithId[] = rawRows.map(
      (item) => ({
        ...item,
        id: generateEvaluatorRuleLogItemKey(item),
      }),
    );

    const allMarkerKeys = uniq(
      flatMap(sortedRowsWithId, (item) =>
        item.markers ? Object.keys(item.markers) : [],
      ),
    ).sort();

    return {
      rows: sortedRowsWithId,
      markerKeys: allMarkerKeys,
    };
  }, [data?.content]);

  const allExpanded = useMemo(
    () => rows.length > 0 && rows.every((row) => expanded[row.id]),
    [rows, expanded],
  );

  const toggleExpandAll = () => {
    if (allExpanded) {
      setExpanded({});
    } else {
      setExpanded((prev) => {
        const next = { ...prev } as Record<string, boolean>;
        rows.forEach((row) => {
          next[row.id] = true;
        });
        return next;
      });
    }
  };

  const columns = useMemo(() => {
    const markerColumns: ColumnData<EvaluatorRuleLogItemWithId>[] =
      markerKeys.map((key) => ({
        id: `marker_${key}`,
        label: key.replace(/_/g, " ").replace(/\b\w/g, (l) => l.toUpperCase()),
        type: COLUMN_TYPE.string,
        accessorFn: (row) => get(row, ["markers", key], ""),
        cell: IdCell as never,
      }));

    const messageColumn: ColumnData<EvaluatorRuleLogItemWithId> = {
      id: "message",
      label: "Message",
      type: COLUMN_TYPE.string,
      cell: ExpandableTextCell as never,
      size: 400,
      customMeta: {
        expandedState: expanded,
        setExpandedState: setExpanded,
        getShortValue: (value: string) => (value || "").split("\n")[0] || "",
        getIsExpandable: (value: string) =>
          (value || "").split("\n").length > 1,
      },
    };

    const allColumns = [...BASE_COLUMNS, ...markerColumns, messageColumn];
    return convertColumnDataToColumn<
      EvaluatorRuleLogItemWithId,
      EvaluatorRuleLogItemWithId
    >(allColumns, {});
  }, [markerKeys, expanded, setExpanded]);

  const resizeConfig = useMemo(
    () => ({
      enabled: true,
      columnSizing: columnsWidth,
      onColumnResize: setColumnsWidth,
    }),
    [columnsWidth, setColumnsWidth],
  );

  const isTableLoading = isPending || (isPlaceholderData && rows.length === 0);

  if (isError && !data) {
    return (
      <NoData
        title="Couldn't load logs"
        message="Check your connection and try again."
      >
        <Button className="mt-5" onClick={() => refetch()}>
          Try again
        </Button>
      </NoData>
    );
  }

  if (!isTableLoading && rows.length === 0) {
    return <NoData message="There are no logs for this rule."></NoData>;
  }

  return (
    <>
      <PageBodyStickyContainer
        className="flex items-center justify-between py-4"
        direction="bidirectional"
        limitWidth
      >
        {title && (
          <h1 className="comet-title-xs truncate break-words">{title}</h1>
        )}
        <div className="ml-auto flex items-center gap-2">
          <RefreshButton
            tooltip="Refresh logs list"
            size="icon-2xs"
            isFetching={isFetching}
            onRefresh={() => refetch()}
          />
          <TooltipWrapper content={allExpanded ? "Collapse all" : "Expand all"}>
            <Button onClick={toggleExpandAll} variant="outline" size="icon-2xs">
              {allExpanded ? <FoldVertical /> : <UnfoldVertical />}
            </Button>
          </TooltipWrapper>
        </div>
      </PageBodyStickyContainer>
      <DataTable
        columns={columns}
        data={rows}
        noData={<DataTableNoData title="There are no logs for this rule." />}
        TableWrapper={PageBodyStickyTableWrapper}
        getRowId={(row) => row.id}
        stickyHeader
        resizeConfig={resizeConfig}
        showSkeleton={isTableLoading}
        showLoadingOverlay={!isTableLoading && isPlaceholderData && isFetching}
      />
    </>
  );
};

export default RuleLogs;
