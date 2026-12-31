import Loader from "@/shared/Loader/Loader"; // expect: outgoing-component
import { Sheet, SheetContent } from "@/ui/sheet"; // expect: outgoing-component
import SideDialog from "../SideDialog/SideDialog"; // expect: outgoing-component
import DataTableEmptyState from "@/shared/DataTableEmptyState/DataTableEmptyState"; // expect: removed-component
import { TokenCount } from "@/shared/TokenCount/TokenCount"; // expect: removed-component
import { toast } from "@/ui/use-toast";

const chartColor = "#5155F5"; // expect: hex-color
const classes = "bg-[#89DEFF] text-light-slate"; // expect: hex-color, light-slate-text
const sizes = "w-[220px] min-h-[38px] rounded-[6px]"; // expect: arbitrary-value, arbitrary-value, arbitrary-value
const notAColor = "bg-[#12345]"; // expect: arbitrary-value
const multiline = `flex
  text-light-slate`; // expect: light-slate-text
const style = { color: "#fff", background: "#00000080" }; // expect: hex-color, hex-color
const label = "Agent insights"; // expect: wrong-term
const missing = "NA"; // expect: wrong-term
const permission = "Agent Insights is missing a permission"; // expect: wrong-term
const judge = "Score with an llm as a judge"; // expect: wrong-term

export const remove = () => {
  if (confirm("Delete?")) return; // expect: browser-dialog
  window.confirm("Sure?"); // expect: browser-dialog
  toast({ title: "Error", description: "Not saved" }); // expect: vague-error
  toast({ description: "Something went wrong. Try again." }); // expect: vague-error
  toast({ description: `Something went wrong: ${label}` }); // expect: vague-error
};

export const Bad = () => (
  <div className={classes} style={style}>
    <button type="button">Go</button> {/* expect: raw-element */}
    <table /> {/* expect: raw-element */}
    <span>Add record</span> {/* expect: wrong-term */}
    <span>LLM-as-a-Judge</span> {/* expect: wrong-term */}
    <h1>Error</h1> {/* expect: vague-error */}
    <h2>
      Something went wrong {/* expect: vague-error */}
    </h2>
    <img alt="Something went wrong" /> {/* expect: vague-error */}
    {[Loader, Sheet, SheetContent, SideDialog, DataTableEmptyState, TokenCount, chartColor, sizes, multiline, missing, permission, judge]}
  </div>
);
