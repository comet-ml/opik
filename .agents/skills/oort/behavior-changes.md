Read this before any change that alters how an existing part of Opik works, including changes meant as UX improvements. It is not an approval step.

## When this applies

The change does any of these:

- Makes an existing flow work differently, not only look different
- Adds a step, a control or an option to an existing pattern
- Solves a problem in a way no file in this folder describes
- Makes one screen behave differently from other screens doing the same job
- Moves, renames or removes something users already rely on
- Changes what opens or triggers something: click, hover, Enter or a keyboard shortcut

If none of these apply, build with the existing patterns and carry on.

## For coding agents

An agent does not change how a pattern behaves on its own. If the task matches "When this applies":

1. Stop before writing code. Say that this changes how something works, name the pattern, and list the other screens that use it. Search the code for the shared component to find them.
2. If a person is available, ask the three questions below unless the task already answers them. Offer a fix inside the pattern first. Then do what they decide.
3. If no person is available, do not change the behavior. Build with the existing pattern, and describe the change you would propose in the PR.
4. Either way, fill in the PR description template below.

## Zoom out one level first

Before deciding how to fix it, step back and answer three questions. Write the answers in the PR description, in a few lines, so the next person has the same context you had.

1. **What is the problem?** What the user is trying to do and where it goes wrong. Not the solution.
2. **How do we know?** What you saw: session recordings, tickets, a customer conversation, usage numbers. If all you have is a hunch, watch five sessions first. An agent asks the person for this and never fills it in from the code.
3. **What is this an instance of?** Which pattern this is, which other screens use it, and what you are assuming about them. A fix for one screen is usually a question about all of them.

## Use the paved path if there is one

Most problems can be fixed inside the pattern: clearer words, a better default or a better empty state. That is the fastest route and needs nothing from anyone.

If the pattern itself has to change, change it once, in the shared component, for every screen that uses it. Do not change it on one screen.

## Who owns what

- **You own the change you ship.** The decision, the result, and checking how it did. If an agent built it, the person who directed the agent owns it.
- **Design owns the patterns.** Whether they still fit together across the product. Design may later change what you shipped so the pattern stays one thing. That is the system being kept, not your work being reversed.
- **Nobody waits for approval.**

## Tell design, then ship

When a change alters a pattern, tell design when you open the PR. You do not need a yes. If design sees a problem or has a better option, it says so as followup.

Either way, the change ships with two things:

- One number that will show whether it worked
- A date when you will look at that number

### PR description template

```markdown
## Behavior change
Pattern:
Other screens that use it:
Problem:
How we know:
What this is an instance of:
Changed in the shared component: yes / no, because
Number to watch:
Look again on:
Design told: yes
```

## If we see it differently

Do not trade opinions. Spend 30 minutes together on the evidence from question 2. If we still disagree, the builder decides and ships as above, and design decides what the pattern becomes afterward.

## Checks

- A change that alters how a pattern behaves has the PR description template filled in.
- A PR built by an agent with no person available changes no behavior. It proposes the change in the PR instead.

## Cases

Short examples of this going wrong and what the better decision was. Add one each time it happens. No names.

### Case template

- **The problem as it was described:**
- **What was built:**
- **Why it was the wrong decision:**
- **What would have been right:**
- **What we changed in the guides because of it:**

### Case: the organization switcher (January 2026)

- **The problem as it was described:** a header redesign for organizations and workspaces.
- **What was built:** the organization list opened on hover instead of on click, and the "Organization settings" button disappeared with the change.
- **Why it was the wrong decision:** the trigger of a shared menu changed without listing what the menu held, so an action users relied on was lost. Review caught it, not the builder.
- **What would have been right:** list every action in the menu before changing how it opens. The team kept the hover, and added a chevron icon button so settings stayed one click away.
- **What we changed in the guides because of it:** "When this applies" now covers changing what opens or triggers something.

### Case: Tab completion in the path field (October 2026)

- **The problem as it was described:** during the online evaluation redesign, Tab completion in the path field got in the way of selecting text with Tab and the arrow keys.
- **What was built:** Tab completion was removed.
- **Why it was the wrong decision:** the only evidence was the builder's own habit. Without Tab, users had to type every letter of a key before "." opened the nested items. It was added back after review.
- **What would have been right:** answer "How do we know?" before changing keyboard behavior, and fix text selection without taking completion away.
- **What we changed in the guides because of it:** "How do we know?" says a hunch is not evidence, and an agent asks the person instead of guessing.

### Case: two create buttons in empty states (October 2026)

- **The problem as it was described:** the new online evaluation page needed an empty state.
- **What was built:** an empty state with two create buttons, following datasets, annotation queues and alerts.
- **Why it was the wrong decision:** those screens already carried the same unreviewed choice, so copying them spread it to one more page.
- **What would have been right:** treat copying the closest screen as a default, not as proof. When it looks accidental, ask, and fix it once in the shared empty state.
- **What we changed in the guides because of it:** `avoid.md` lists two create buttons in one empty state, and design took a follow-up to make the empty states consistent.

### Case: "View in test suite" from an experiment (September 2026, OPIK-8595)

- **The problem as it was described:** people reviewing an experiment item wanted to see its source item.
- **What was built:** the button left the experiment, went to the test suite or dataset page, and opened an empty item panel there.
- **Why it was the wrong decision:** it broke the reviewer's flow and showed nothing. Elsewhere in Opik, related items open in a side panel on top of the current view.
- **What would have been right:** open the source item in a panel in context, with its data, and return to the same state on close.
- **What we changed in the guides because of it:** the experiment bugsmash flags in-context panels versus redirects as a product-wide pattern decision still to make. Until design makes it, open related items in a side panel, as most of Opik does.
