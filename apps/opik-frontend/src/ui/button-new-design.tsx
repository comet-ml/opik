import * as React from "react";
import { cva } from "class-variance-authority";
import isNumber from "lodash/isNumber";
import isString from "lodash/isString";

export const newDesignButtonVariants = cva(
  "group inline-flex items-center justify-center gap-0.5 whitespace-nowrap rounded-ds-2 text-ds-body-small transition-colors focus-visible:outline-none focus-visible:ring-1 focus-visible:ring-ds-focus disabled:pointer-events-none disabled:opacity-60 [&>svg]:mx-0 [&>svg]:size-3 [&>svg]:shrink-0",
  {
    variants: {
      look: {
        default: "text-ds-body-small-strong text-ds-on-inverse",
        outline:
          "border bg-ds-primary focus-visible:border-ds-focus focus-visible:ring-0",
        ghost: "",
        link: "text-ds-primary underline underline-offset-4 hover:text-ds-brand",
      },
      destructive: { true: "", false: "" },
      size: {
        text: "h-6 px-1.5",
        icon: "size-6",
        smallText: "h-4 px-0.5",
        smallIcon: "size-4",
      },
    },
    compoundVariants: [
      {
        look: "default",
        destructive: false,
        className:
          "bg-ds-inverse hover:bg-ds-inverse/80 active:bg-ds-inverse/60",
      },
      {
        look: "default",
        destructive: true,
        className:
          "bg-ds-status-error-text hover:bg-ds-status-error-text/80 active:bg-ds-status-error-text/60",
      },
      {
        look: "outline",
        destructive: false,
        className: "border-ds-default hover:border-ds-default-hover",
      },
      {
        look: "outline",
        destructive: true,
        className: "border-ds-status-error",
      },
      {
        look: ["outline", "ghost"],
        destructive: false,
        className:
          "text-ds-primary hover:bg-ds-primary-hover active:bg-ds-primary-active data-[state=open]:bg-ds-primary-active",
      },
      {
        look: ["outline", "ghost"],
        destructive: true,
        className:
          "text-ds-status-error hover:bg-ds-status-error/10 active:bg-ds-status-error/20 data-[state=open]:bg-ds-status-error/20",
      },
      { look: "link", className: "px-0" },
    ],
  },
);

const isText = (node: React.ReactNode) => isString(node) || isNumber(node);

// Text sits 8px from the edge and an icon 6px, so the text needs 2px of its own.
// CSS can't pad bare text next to an icon, so it gets a <span>.
export const padButtonText = (
  children: React.ReactNode,
  asChild: boolean,
): React.ReactNode => {
  if (asChild) {
    if (!React.isValidElement<React.PropsWithChildren>(children))
      return children;
    return React.cloneElement(
      children,
      undefined,
      padButtonText(children.props.children, false),
    );
  }

  const nodes = React.Children.toArray(children);
  if (!nodes.some(isText)) return children;

  const groups: React.ReactNode[][] = [];
  nodes.forEach((node) => {
    const group = groups.at(-1);
    if (group && isText(node) && isText(group[0])) group.push(node);
    else groups.push([node]);
  });

  return groups.map((group, index) =>
    isText(group[0]) ? (
      <span key={index} className="px-0.5">
        {group}
      </span>
    ) : (
      group[0]
    ),
  );
};
