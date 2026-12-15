import React from "react";
import { RotateCw } from "lucide-react";
import FirstRunFrame from "@/v2/pages/TopicsPage/FirstRun/FirstRunFrame";

const FirstRunFailed: React.FC = () => (
  <>
    <FirstRunFrame.Icon icon={RotateCw} />
    <FirstRunFrame.Title>Topics are not ready yet</FirstRunFrame.Title>
    <FirstRunFrame.Text>
      The last build did not finish. Topics tries again automatically, so you
      can leave this page.
    </FirstRunFrame.Text>
  </>
);

export default FirstRunFailed;
