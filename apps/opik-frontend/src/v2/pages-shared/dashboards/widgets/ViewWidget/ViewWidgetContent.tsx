import React from "react";
import {
  ViewHost,
  unsupportedReason,
  type HostAdapter,
} from "opik-genui/ViewHost";
import type { View } from "opik-genui/view";
import "opik-genui/styles.css";

import DashboardWidget from "@/shared/Dashboard/DashboardWidget/DashboardWidget";
import ChartSkeleton from "@/shared/VegaChart/ChartSkeleton";
import { statusOf } from "@/api/dashboards/useDashboardWidgetQuery";

type ViewWidgetContentProps = {
  hasView: boolean;
  view: View | null;
  isPending: boolean;
  error: Error | null;
  inputError: { title: string; message: string } | null;
  adapter: HostAdapter;
  computedAt: number | null;
  isLoadingLibraries: boolean;
};

const ViewWidgetContent: React.FC<ViewWidgetContentProps> = ({
  hasView,
  view,
  isPending,
  error,
  inputError,
  adapter,
  computedAt,
  isLoadingLibraries,
}) => {
  if (!hasView) {
    return (
      <DashboardWidget.EmptyState
        title="No view"
        message="This widget has no view"
      />
    );
  }

  if (statusOf(error) === 403) {
    return (
      <DashboardWidget.EmptyState
        title="No access to this view"
        message="You don't have permission to see generated views. Ask a workspace admin for access"
      />
    );
  }

  if (statusOf(error) === 404) {
    return (
      <DashboardWidget.EmptyState
        title="View not found"
        message="The view this widget shows no longer exists"
      />
    );
  }

  if (error) {
    return (
      <DashboardWidget.ErrorState
        title="View failed to load"
        message="The version of the view this widget shows could not be loaded"
        error={error}
      />
    );
  }

  if (isPending || !view) {
    return <ChartSkeleton className="size-full" />;
  }

  if (inputError) {
    return (
      <DashboardWidget.EmptyState
        title={inputError.title}
        message={inputError.message}
      />
    );
  }

  const reason = unsupportedReason(view);
  if (reason) {
    return (
      <DashboardWidget.ErrorState title="View not supported" message={reason} />
    );
  }

  return (
    <div className="relative size-full">
      <div className="size-full overflow-auto p-2">
        <ViewHost view={view} adapter={adapter} />
      </div>
      {(isLoadingLibraries ||
        (computedAt === null && Object.keys(view.inputs).length > 0)) && (
        <ChartSkeleton className="absolute inset-0 size-full bg-background" />
      )}
    </div>
  );
};

export default ViewWidgetContent;
