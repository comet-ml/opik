import React from "react";
import { describe, expect, it, vi } from "vitest";
import { act, fireEvent, render, screen } from "@testing-library/react";
import {
  createBrowserHistory,
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Link,
  Outlet,
  RouterProvider,
} from "@tanstack/react-router";
import { installBrowserBackGuard } from "@/lib/browserBackGuard";
import useNavigationBlocker from "./useNavigationBlocker";

installBrowserBackGuard();

const Editor: React.FC<{
  dirty: boolean;
  onLeave: () => void;
  blockBrowserHistory?: boolean;
}> = ({ dirty, onLeave, blockBrowserHistory }) => {
  const { DialogComponent } = useNavigationBlocker({
    condition: dirty,
    title: "Discard your changes?",
    description: "The prices and note you changed here aren't saved yet.",
    confirmText: "Discard",
    cancelText: "Keep editing",
    onLeave,
    blockBrowserHistory,
  });

  return (
    <>
      <p>Editor page</p>
      <Link to="/other">Other</Link>
      {DialogComponent}
    </>
  );
};

const routeTreeFor = (
  dirty: boolean,
  onLeave: () => void,
  blockBrowserHistory = false,
) => {
  const rootRoute = createRootRoute({ component: Outlet });
  return rootRoute.addChildren([
    createRoute({
      getParentRoute: () => rootRoute,
      path: "/",
      component: () => (
        <Editor
          dirty={dirty}
          onLeave={onLeave}
          blockBrowserHistory={blockBrowserHistory}
        />
      ),
    }),
    createRoute({
      getParentRoute: () => rootRoute,
      path: "/other",
      component: () => <p>Other page</p>,
    }),
  ]);
};

const renderAt = async (dirty: boolean, onLeave = vi.fn()) => {
  const router = createRouter({
    routeTree: routeTreeFor(dirty, onLeave),
    history: createMemoryHistory({
      initialEntries: ["/other", "/"],
      initialIndex: 1,
    }),
  });

  await router.load();
  render(<RouterProvider router={router} />);
  await screen.findByText("Editor page");
  return { router, onLeave };
};

// A real window history, so the Back is the browser's own popstate, which the
// router applies without asking its blockers.
const renderInBrowserAt = async (
  blockBrowserHistory: boolean,
  onLeave = vi.fn(),
) => {
  window.history.replaceState(null, "", "/other");
  const router = createRouter({
    routeTree: routeTreeFor(true, onLeave, blockBrowserHistory),
    history: createBrowserHistory(),
  });
  await router.load();
  render(<RouterProvider router={router} />);
  await act(() => router.navigate({ to: "/" }));
  await screen.findByText("Editor page");
  return { router, onLeave };
};

const browserBack = () => act(() => window.history.back());

const pathsTheRouterHears = (router: ReturnType<typeof createRouter>) => {
  const paths: string[] = [];
  router.history.subscribe(() => paths.push(router.history.location.pathname));
  return paths;
};

const beforeUnloadIsCancelled = () => {
  const event = new Event("beforeunload", { cancelable: true });
  window.dispatchEvent(event);
  return event.defaultPrevented;
};

describe("useNavigationBlocker", () => {
  it("stops a link while dirty and stays on Keep editing", async () => {
    await renderAt(true);

    fireEvent.click(screen.getByText("Other"));
    fireEvent.click(
      await screen.findByRole("button", { name: "Keep editing" }),
    );

    expect(screen.getByText("Editor page")).toBeInTheDocument();
    expect(screen.queryByText("Other page")).toBeNull();
  });

  it("stops the router's Back while dirty, and Discard leaves and calls onLeave", async () => {
    const { router, onLeave } = await renderAt(true);

    act(() => router.history.back());
    expect(
      await screen.findByText("Discard your changes?"),
    ).toBeInTheDocument();
    expect(screen.getByText("Editor page")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Discard" }));

    expect(await screen.findByText("Other page")).toBeInTheDocument();
    expect(onLeave).toHaveBeenCalledTimes(1);
  });

  it("lets a clean page leave without asking", async () => {
    const { onLeave } = await renderAt(false);

    fireEvent.click(screen.getByText("Other"));

    expect(await screen.findByText("Other page")).toBeInTheDocument();
    expect(screen.queryByText("Discard your changes?")).toBeNull();
    expect(onLeave).not.toHaveBeenCalled();
  });

  it("holds the browser's own Back while dirty, and Discard repeats it without adding an entry", async () => {
    const { router, onLeave } = await renderInBrowserAt(true);
    const heard = pathsTheRouterHears(router);
    const entries = window.history.length;

    await browserBack();

    expect(
      await screen.findByText("Discard your changes?"),
    ).toBeInTheDocument();
    expect(window.location.pathname).toBe("/");
    expect(heard).toEqual([]);
    expect(screen.getByText("Editor page")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Discard" }));

    expect(await screen.findByText("Other page")).toBeInTheDocument();
    expect(window.location.pathname).toBe("/other");
    expect(window.history.length).toBe(entries);
    expect(onLeave).toHaveBeenCalledTimes(1);
  });

  it("stays on Keep editing after the browser's own Back", async () => {
    const { router } = await renderInBrowserAt(true);
    const heard = pathsTheRouterHears(router);

    await browserBack();
    fireEvent.click(
      await screen.findByRole("button", { name: "Keep editing" }),
    );

    expect(window.location.pathname).toBe("/");
    expect(heard).toEqual([]);
    expect(screen.getByText("Editor page")).toBeInTheDocument();
  });

  it("leaves the browser's own Back alone without blockBrowserHistory", async () => {
    await renderInBrowserAt(false);

    await browserBack();

    expect(await screen.findByText("Other page")).toBeInTheDocument();
  });

  it("asks the browser before a reload only while dirty", async () => {
    await renderAt(true);
    expect(beforeUnloadIsCancelled()).toBe(true);
  });

  it("leaves a reload alone while clean", async () => {
    await renderAt(false);
    expect(beforeUnloadIsCancelled()).toBe(false);
  });
});
