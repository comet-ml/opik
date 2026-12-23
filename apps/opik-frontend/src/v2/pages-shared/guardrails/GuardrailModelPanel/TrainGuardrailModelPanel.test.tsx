import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { TooltipProvider } from "@/ui/tooltip";
import TrainGuardrailModelPanel from "./TrainGuardrailModelPanel";

const mocks = vi.hoisted(() => ({ createModel: vi.fn() }));

vi.mock("@/api/guardrail-models/useGuardrailModelCreateMutation", () => ({
  default: () => ({ mutateAsync: mocks.createModel }),
}));
vi.mock("@/ui/use-toast", () => ({ useToast: () => ({ toast: vi.fn() }) }));

const GOOD_FILE = new File(
  ['{"text": "refund now", "label": "yes"}'],
  "train.jsonl",
);
const BAD_FILE = new File(
  ['{"text": "refund now", "label": "maybe"}'],
  "train.jsonl",
);

const renderPanel = () => {
  const setOpen = vi.fn();
  render(
    <TooltipProvider>
      <TrainGuardrailModelPanel open setOpen={setOpen} />
    </TooltipProvider>,
  );
  return setOpen;
};

const pickFile = (file: File) =>
  fireEvent.change(document.querySelector('input[type="file"]')!, {
    target: { files: [file] },
  });

const fillForm = async () => {
  fireEvent.change(screen.getByLabelText("Name"), {
    target: { value: "refund-promises" },
  });
  fireEvent.change(screen.getByLabelText("What the model should flag"), {
    target: { value: "Does the text promise a refund?" },
  });
  pickFile(GOOD_FILE);
  await screen.findByText("train.jsonl");
};

const submit = () =>
  fireEvent.click(screen.getByRole("button", { name: "Start training" }));

const httpError = (status: number, errors?: string[]) =>
  Object.assign(new Error("Request failed"), {
    response: { status, data: errors && { errors } },
  });

describe("TrainGuardrailModelPanel", () => {
  beforeEach(() => vi.clearAllMocks());

  it("puts a 409 on the name, so the attached file stays", async () => {
    mocks.createModel.mockRejectedValue(httpError(409));
    renderPanel();
    await fillForm();

    submit();

    expect(
      await screen.findByText("A model with this name already exists"),
    ).toBeInTheDocument();
    expect(screen.getByText("train.jsonl")).toBeInTheDocument();
  });

  it("puts a 400 under the file, one line per problem", async () => {
    mocks.createModel.mockRejectedValue(
      httpError(400, ["Too few rows: 1, at least 20", "No row is labelled no"]),
    );
    renderPanel();
    await fillForm();

    submit();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Too few rows: 1, at least 20");
    expect(alert).toHaveTextContent("No row is labelled no");
  });

  it("puts any other failure under the form", async () => {
    mocks.createModel.mockRejectedValue(httpError(503));
    renderPanel();
    await fillForm();

    submit();

    expect(await screen.findByText("Request failed")).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("keeps a refused file's problems through a submit, rather than asking for a file", async () => {
    renderPanel();
    fireEvent.change(screen.getByLabelText("Name"), {
      target: { value: "refund-promises" },
    });
    pickFile(BAD_FILE);
    expect(await screen.findByRole("alert")).toHaveTextContent(
      'Line 1: "label" must be "yes" or "no"',
    );

    submit();

    await waitFor(() =>
      expect(
        screen.getByText(/Describe what the model should flag/),
      ).toBeInTheDocument(),
    );
    expect(screen.getByRole("alert")).toHaveTextContent("Line 1:");
    expect(
      screen.queryByText("A labelled .jsonl file is required"),
    ).not.toBeInTheDocument();
    expect(mocks.createModel).not.toHaveBeenCalled();
  });

  it("asks for a file when none was picked", async () => {
    renderPanel();

    submit();

    expect(
      await screen.findByText("A labelled .jsonl file is required"),
    ).toBeInTheDocument();
  });

  it("closes an untouched form at once, and asks before discarding a filled one", () => {
    const setOpen = renderPanel();
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(setOpen).toHaveBeenCalledWith(false);
    setOpen.mockClear();

    fireEvent.change(screen.getByLabelText("Name"), {
      target: { value: "refund-promises" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Close" }));
    expect(setOpen).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole("button", { name: "Discard changes" }));
    expect(setOpen).toHaveBeenCalledWith(false);
  });
});
