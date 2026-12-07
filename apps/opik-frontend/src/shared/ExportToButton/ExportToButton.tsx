import React, { useCallback, useState } from "react";
import { Download, Loader2 } from "lucide-react";
import FileSaver from "file-saver";
import { json2csv } from "json-2-csv";
import get from "lodash/get";
import { Button, ButtonProps } from "@/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import { useToast } from "@/ui/use-toast";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";

type ExportToButtonProps = {
  generateFileName: (extension: string) => string;
  getData: () => Array<object> | Promise<Array<object>>;
  // The rows to write as CSV when they differ from the JSON rows, as nested values don't fit a cell.
  getCsvData?: () => Array<object> | Promise<Array<object>>;
  disabled: boolean;
  tooltipContent?: string | React.ReactElement;
  buttonVariant?: "outline" | "ghost" | "ghostInverted";
  buttonSize?: ButtonProps["size"];
};

const ExportToButton: React.FC<ExportToButtonProps> = ({
  generateFileName,
  getData,
  getCsvData,
  disabled,
  tooltipContent,
  buttonVariant = "outline",
  buttonSize = "icon-sm",
}) => {
  const [open, setOpen] = useState<boolean>(false);
  const [loading, setLoading] = useState<boolean>(false);
  const { toast } = useToast();

  const handleExport = useCallback(
    async (
      exportFn: (data: Array<object>) => void,
      getRows: () => Array<object> | Promise<Array<object>> = getData,
    ) => {
      setLoading(true);
      try {
        const mappedRows = await Promise.resolve(getRows());
        exportFn(mappedRows);
        setOpen(false);
      } catch (error) {
        const message = get(
          error,
          ["response", "data", "message"],
          get(error, "message", "Failed to fetch data for export"),
        );
        toast({
          title: "Export failed",
          description: message,
          variant: "destructive",
        });
      } finally {
        setLoading(false);
      }
    },
    [getData, toast],
  );

  const exportCSVHandler = useCallback(() => {
    handleExport((mappedRows: Array<object>) => {
      const fileName = generateFileName("csv");

      FileSaver.saveAs(
        new Blob(
          [
            json2csv(mappedRows, {
              arrayIndexesAsKeys: true,
              escapeHeaderNestedDots: false,
            }),
          ],
          {
            type: "text/csv;charset=utf-8",
          },
        ),
        fileName,
      );
    }, getCsvData);
  }, [handleExport, generateFileName, getCsvData]);

  const exportJSONHandler = useCallback(() => {
    handleExport((mappedRows: Array<object>) => {
      const fileName = generateFileName("json");

      FileSaver.saveAs(
        new Blob([JSON.stringify(mappedRows, null, 2)], {
          type: "application/json;charset=utf-8",
        }),
        fileName,
      );
    });
  }, [handleExport, generateFileName]);
  const handleOpenChange = useCallback(
    (newOpen: boolean) => {
      if (disabled && newOpen) return;
      setOpen(newOpen);
    },
    [disabled],
  );

  const buttonElement = (
    <Button
      variant={buttonVariant}
      size={buttonSize}
      disabled={disabled || loading}
    >
      {loading ? <Loader2 className="animate-spin" /> : <Download />}
    </Button>
  );

  return (
    <DropdownMenu open={open} onOpenChange={handleOpenChange}>
      <TooltipWrapper content={disabled ? tooltipContent : "Export"}>
        <DropdownMenuTrigger asChild>
          {disabled && tooltipContent ? (
            <span className="inline-block cursor-not-allowed">
              {buttonElement}
            </span>
          ) : (
            buttonElement
          )}
        </DropdownMenuTrigger>
      </TooltipWrapper>
      <DropdownMenuContent align="end" className="w-52">
        <DropdownMenuItem
          onClick={exportCSVHandler}
          disabled={disabled || loading}
        >
          Export as CSV
        </DropdownMenuItem>
        <DropdownMenuItem
          onClick={exportJSONHandler}
          disabled={disabled || loading}
        >
          Export as JSON
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
};

export default ExportToButton;
