import { savedRowNote } from "./single";
import type { ModelPriceProblem, ModelPriceRow } from "./types";

const noBase: ModelPriceProblem = {
  row: 0,
  field: "model",
  code: "no_base",
  message:
    "No built-in price for 'acme' on any provider: rates left unset bill nothing, and cached tokens bill at the input price",
};

const row = (prices: Partial<ModelPriceRow> = {}): ModelPriceRow => ({
  model: "acme",
  provider: "",
  kind: "fixed",
  ...prices,
});

describe("savedRowNote", () => {
  it("says which token prices bill nothing on a model Opik has no price for", () => {
    expect(savedRowNote([noBase], row(), true)).toBe(
      "Opik has no built-in price for this model, so input and output tokens bill nothing until you set their prices.",
    );
  });

  it("says cached tokens bill at the input price once input is set", () => {
    expect(
      savedRowNote([noBase], row({ input_price: "2", output_price: "" }), true),
    ).toBe(
      "Opik has no built-in price for this model, so output tokens bill nothing until you set a price, and cached tokens without a price bill at the input price.",
    );
  });

  it("says nothing about a model with every token price set", () => {
    expect(
      savedRowNote(
        [noBase],
        row({
          input_price: "2",
          output_price: "8",
          cache_read_price: "1",
          cache_write_price: "3",
        }),
        true,
      ),
    ).toBeUndefined();
  });

  it("names the provider Opik has no prices for, without the row's position", () => {
    const note = savedRowNote(
      [
        {
          row: 3,
          field: "provider",
          code: "provider_unpriced",
          message:
            "No built-in price is filed under 'acme-cloud', so only these rows price its spans",
        },
      ],
      row({ provider: "acme-cloud", input_price: "1", output_price: "1" }),
      true,
    );
    expect(note).toBe(
      "Opik has no built-in prices for acme-cloud, so only your organization's prices apply to its spans.",
    );
  });

  it("leaves out warnings the save already asked about, and keeps the name notes", () => {
    const note = savedRowNote(
      [
        {
          row: 0,
          field: "input_price",
          code: "price_out_of_range",
          message: "Input is far from the built-in price",
        },
        {
          row: 0,
          field: "model",
          code: "name_normalized",
          message: "Saved as 'gpt-4o'",
        },
      ],
      row({ input_price: "1" }),
      false,
    );
    expect(note).toBe("Saved as 'gpt-4o'");
  });

  it("says nothing after removing a row", () => {
    expect(savedRowNote([noBase], undefined, true)).toBeUndefined();
  });
});
