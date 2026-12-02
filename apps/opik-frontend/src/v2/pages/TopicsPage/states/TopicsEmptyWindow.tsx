import React from "react";
import NoData from "@/shared/NoData/NoData";

const TopicsEmptyWindow: React.FC = () => (
  <NoData message="No topic had traces in the last 30 days. The map shows again as new traces arrive." />
);

export default TopicsEmptyWindow;
