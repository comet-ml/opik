.PHONY: help hooks hooks-remove precommit precommit-all

help:
	@echo "Git Hooks (pre-commit framework — install once per clone)"
	@echo ""
	@echo "  make hooks         - Install the pre-commit framework hook"
	@echo "  make hooks-remove  - Uninstall the pre-commit framework hook"
	@echo ""
	@echo "Lint Checks (root .pre-commit-config.yaml is the single source of truth)"
	@echo "  make precommit       - Run hooks on changed files (vs origin/main)"
	@echo "  make precommit-all   - Run all hooks on the whole repo (full audit)"
	@echo ""

# Install the pre-commit framework hook (writes .git/hooks/pre-commit).
hooks:
	@command -v pre-commit >/dev/null 2>&1 || { \
		echo "Error: pre-commit not found. Install it: pip install pre-commit (or brew install pre-commit)."; \
		exit 1; \
	}
	@# pre-commit refuses to install while core.hooksPath is set (it would write a
	@# hook git then ignores). Detect it and tell the user exactly how to clear it,
	@# rather than silently mutating their git config.
	@hp=$$(git config --get core.hooksPath || true); \
	if [ -n "$$hp" ]; then \
		echo "Error: core.hooksPath is set to '$$hp', which makes pre-commit refuse to install"; \
		echo "       (a hook written to .git/hooks would be ignored by git)."; \
		echo "       Clear it, then re-run 'make hooks':"; \
		echo "         git config --unset core.hooksPath        # local (this repo)"; \
		echo "         git config --global --unset core.hooksPath  # if it was set globally"; \
		exit 1; \
	fi
	@# -f: install only pre-commit's hook, never chain a pre-existing one in
	@# "migration mode" (a stale chained hook breaks commits). See OPIK-7235.
	@pre-commit install -f
	@# Clear any legacy hook a prior non-force install left behind.
	@rm -f "$$(git rev-parse --git-path hooks)/pre-commit.legacy"
	@echo "pre-commit hook installed."

# Uninstall the pre-commit framework hook.
hooks-remove:
	@command -v pre-commit >/dev/null 2>&1 || { \
		echo "pre-commit not found; nothing to uninstall."; \
		exit 0; \
	}
	@pre-commit uninstall
	@echo "pre-commit hook removed."

# Run all hooks on files changed vs origin/main (the same hooks a commit runs,
# but over the branch diff). Mirrors how CI lints a PR.
precommit:
	@command -v pre-commit >/dev/null 2>&1 || { \
		echo "Error: pre-commit not found. Install it: pip install pre-commit (or brew install pre-commit)."; \
		exit 1; \
	}
	@git fetch -q origin main 2>/dev/null || true
	@pre-commit run --from-ref origin/main --to-ref HEAD --show-diff-on-failure --verbose

# Full-repo audit: run every hook against every file. Slow; surfaces pre-existing
# debt. Not a routine gate (commits and CI are changed-files-only).
precommit-all:
	@command -v pre-commit >/dev/null 2>&1 || { \
		echo "Error: pre-commit not found. Install it: pip install pre-commit (or brew install pre-commit)."; \
		exit 1; \
	}
	@pre-commit run --all-files --show-diff-on-failure --verbose
