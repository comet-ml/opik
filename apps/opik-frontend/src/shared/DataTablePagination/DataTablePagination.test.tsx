import React, { useState } from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";

import DataTablePagination from "./DataTablePagination";

type PaginationHarnessProps = {
  initialPage: number;
  initiallyResolved: boolean;
  resolvedTotal?: number;
};

const PaginationHarness = ({
  initialPage,
  initiallyResolved,
  resolvedTotal = 25,
}: PaginationHarnessProps) => {
  const [page, setPage] = useState(initialPage);
  const [resolved, setResolved] = useState(initiallyResolved);

  return (
    <>
      <button onClick={() => setResolved(true)}>Resolve page</button>
      <DataTablePagination
        page={page}
        pageChange={(nextPage) => {
          setPage(nextPage);
          setResolved(false);
        }}
        size={10}
        total={resolved ? resolvedTotal : 0}
        isLoadingTotal={!resolved}
      />
    </>
  );
};

describe("DataTablePagination", () => {
  it("keeps a directly linked final page while its total is unresolved", () => {
    render(<PaginationHarness initialPage={3} initiallyResolved={false} />);

    fireEvent.click(screen.getByRole("button", { name: "Resolve page" }));

    expect(screen.getByText("Showing 21-25 of 25")).toBeInTheDocument();
  });

  it("keeps the selected final page while navigation loads its total", () => {
    render(
      <PaginationHarness
        initialPage={1}
        initiallyResolved
        resolvedTotal={15}
      />,
    );

    fireEvent.click(screen.getAllByRole("button")[4]);
    fireEvent.click(screen.getByRole("button", { name: "Resolve page" }));

    expect(screen.getByText("Showing 11-15 of 15")).toBeInTheDocument();
  });
});
