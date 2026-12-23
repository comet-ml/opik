import React from "react";
import NoData from "@/shared/NoData/NoData";

const TopicsLoadError: React.FC = () => (
  <NoData
    title="Something went wrong"
    message="Failed to load topics. Please try again later."
  />
);

export default TopicsLoadError;
