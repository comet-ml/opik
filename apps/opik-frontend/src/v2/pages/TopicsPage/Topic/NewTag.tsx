import React from "react";
import { Tag } from "@/ui/tag";

const NewTag: React.FC = () => (
  <Tag
    size="sm"
    className="shrink-0 bg-primary-foreground px-1 text-[10px] font-medium leading-[14px] text-foreground"
  >
    New
  </Tag>
);

export default NewTag;
