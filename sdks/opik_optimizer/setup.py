from setuptools import find_packages, setup

setup(
    name="opik-optimizer",
    description="Agent optimization with Opik",
    author="Comet ML",
    author_email="support@comet.com",
    license="Apache 2.0",
    long_description=open("README.md", encoding="utf-8").read(),
    long_description_content_type="text/markdown",
    url="https://github.com/comet-ml/opik",
    packages=find_packages(where="src"),
    package_dir={"": "src"},
    package_data={
        "opik_optimizer": ["data/*.json", "data/*.jsonl"],
    },
    python_requires=">=3.10,<3.17",
    install_requires=[
        "datasets",
        "deap>=1.4.3",
        "hf_xet",
        # LiteLLM dependency comments:
        # - Exclude 1.81.x: HTTP client closed during concurrent calls
        #   See: https://github.com/BerriAI/litellm/issues/19608
        # - Exclude 1.82.7, 1.82.8: compromised in supply chain attack (TeamPCP)
        #   See: https://docs.litellm.ai/blog/security-update-march-2026
        # - Exclude 1.81.*, 1.82.*, 1.83.0-1.83.6: CVE-2026-42208 (SQL injection in proxy auth path,
        #   affects 1.81.16-1.83.6, fixed in 1.83.7).
        #   See: https://docs.litellm.ai/blog/cve-2026-42208-litellm-proxy-sql-injection
        # Please keep this list in sync with the one in sdks/opik_optimizer/pyproject.toml
        # - Cap Python 3.10 at <1.97: litellm declares requires-python >=3.10 but ships 3.11+
        #   typing, and every recent break has been 3.10-only with a distinct root cause:
        #     1.97.*     Message model unconstructible -- the nested forward reference
        #                ChatCompletionReasoningSummaryTextBlock never resolves, so every
        #                completion() raises PydanticUserError.
        #                https://github.com/BerriAI/litellm/issues/36384
        #     1.98.0rc1  ImportError: cannot import name 'NotRequired' from 'typing'
        #                typing.NotRequired does not exist on 3.10 (added in 3.11);
        #                litellm should import it from typing_extensions.
        #   Both are still unfixed on litellm main, so 1.99+ is expected to break on 3.10 too.
        #   The cap is the standing guard; 3.11+ deliberately stays uncapped. Lift it once
        #   upstream actually tests 3.10 (or once we drop 3.10 -- see OPIK_7955).
        "litellm>=1.79.2,!=1.81.*,!=1.82.*,!=1.83.0,!=1.83.1,!=1.83.2,!=1.83.3,!=1.83.4,!=1.83.5,!=1.83.6,!=1.92.*,<1.97; python_version < '3.11'",
        "litellm>=1.79.2,!=1.81.*,!=1.82.*,!=1.83.0,!=1.83.1,!=1.83.2,!=1.83.3,!=1.83.4,!=1.83.5,!=1.83.6,!=1.92.*; python_version >= '3.11'",
        # Keep in step with pyproject.toml, which is what the build reads; the
        # floor is there to keep orjson out. This copy had drifted to 1.7.17.
        "opik>=2.4.22",
        "optuna",
        "pandas",
        "pydantic",
        "pyrate-limiter",
        "tqdm",
        "rich",
    ],
    # dev requirements and optional dependencies
    extras_require={
        "dev": [
            "pytest",
            "pytest-cov",
            # "google-adk",
            "langgraph",
            "gepa>=0.0.7",
        ],
    },
    classifiers=[
        "Development Status :: 3 - Alpha",
        "Intended Audience :: Developers",
        "Programming Language :: Python :: 3",
        "Programming Language :: Python :: 3.10",
        "Programming Language :: Python :: 3.11",
        "Programming Language :: Python :: 3.12",
        "Programming Language :: Python :: 3.13",
        "Programming Language :: Python :: 3.14",
        "Programming Language :: Python :: 3.15",
        "Programming Language :: Python :: 3.16",
    ],
)
