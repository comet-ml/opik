import React from "react";
import { cn } from "@/lib/utils";
import SectionCard from "@/v2/pages-shared/SectionCard/SectionCard";

type TopicSectionProps = {
  title: string;
  className?: string;
  children: React.ReactNode;
};

// A panel section: the title sits closer to its content than SectionCard's default gap.
const TopicSection: React.FC<TopicSectionProps> = ({
  title,
  className,
  children,
}) => (
  <SectionCard className={cn("gap-0", className)}>
    <SectionCard.Title className="pb-1.5 pt-0.5">{title}</SectionCard.Title>
    {children}
  </SectionCard>
);

export default TopicSection;
