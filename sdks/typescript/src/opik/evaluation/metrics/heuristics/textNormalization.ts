const DOTLESS_I = "ı";

// JS has no casefold(). Lower, upper, then lower again, one code point at a
// time, matches Python's str.casefold() on every assigned code point except
// the dotless i, which Python keeps. Lowering first lets "ẞ" expand to "ss".
// Folding the whole string at once would apply the Greek final-sigma rule, so
// "Σ" would fold differently at the end of a word.
export function caseFold(text: string): string {
  let folded = "";
  for (const char of text) {
    folded +=
      char === DOTLESS_I
        ? char
        : char.toLowerCase().toUpperCase().toLowerCase();
  }
  return folded;
}

export function keepCase(text: string): string {
  return text.normalize("NFC");
}

// NFC runs again after folding because folding can produce decomposed sequences.
export function foldCase(text: string): string {
  return keepCase(caseFold(keepCase(text)));
}

export function normalizeText(text: string, caseSensitive: boolean): string {
  return caseSensitive ? keepCase(text) : foldCase(text);
}
