import { describe, it, expect } from "vitest";
import { OpikQueryLanguage } from "../../../src/opik/query/OpikQueryLanguage";

describe("OpikQueryLanguage", () => {
  describe("valid OQL expressions", () => {
    it("should parse simple string equality", () => {
      const oql = new OpikQueryLanguage('name = "test"');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "name",
        operator: "=",
        value: "test",
      });
    });

    it("should parse numeric greater than", () => {
      const oql = new OpikQueryLanguage("usage.total_tokens > 100");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "usage.total_tokens",
        operator: ">",
        value: "100",
      });
    });

    it("should parse contains operator", () => {
      const oql = new OpikQueryLanguage('tags contains "important"');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "tags",
        operator: "contains",
        value: "important",
      });
    });

    it("should parse feedback scores with quoted key", () => {
      const oql = new OpikQueryLanguage(
        'feedback_scores."Answer Relevance" < 0.8',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "feedback_scores",
        key: "Answer Relevance",
        operator: "<",
        value: "0.8",
      });
    });

    it("should parse metadata with key", () => {
      const oql = new OpikQueryLanguage('metadata.version = "1.0"');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "metadata",
        key: "version",
        operator: "=",
        value: "1.0",
      });
    });

    it("should parse decimal numbers", () => {
      const oql = new OpikQueryLanguage("total_estimated_cost >= 1.5");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "total_estimated_cost",
        operator: ">=",
        value: "1.5",
      });
    });

    it("should parse negative numbers", () => {
      const oql = new OpikQueryLanguage("duration > -10");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "duration",
        operator: ">",
        value: "-10",
      });
    });

    it("should parse negative decimal numbers", () => {
      const oql = new OpikQueryLanguage("duration > -0.25 and duration < 10");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(2);
      expect(parsed![0]).toMatchObject({
        field: "duration",
        operator: ">",
        value: "-0.25",
      });
      expect(parsed![1]).toMatchObject({ value: "10" });
    });

    it("should parse not_contains operator", () => {
      const oql = new OpikQueryLanguage('output not_contains "error"');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "output",
        operator: "not_contains",
        value: "error",
      });
    });

    it("should parse starts_with operator", () => {
      const oql = new OpikQueryLanguage('name starts_with "test_"');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "name",
        operator: "starts_with",
        value: "test_",
      });
    });

    it("should parse ends_with operator", () => {
      const oql = new OpikQueryLanguage('name ends_with "_test"');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "name",
        operator: "ends_with",
        value: "_test",
      });
    });

    it("should parse not equals operator", () => {
      const oql = new OpikQueryLanguage('name != "failed"');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "name",
        operator: "!=",
        value: "failed",
      });
    });

    it("should parse is_empty operator for lists", () => {
      const oql = new OpikQueryLanguage("tags is_empty");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "tags",
        operator: "is_empty",
        value: null,
      });
    });

    it("should parse is_not_empty operator for lists", () => {
      const oql = new OpikQueryLanguage("tags is_not_empty");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "tags",
        operator: "is_not_empty",
        value: null,
      });
    });

    it("should parse is_empty operator for feedback scores", () => {
      const oql = new OpikQueryLanguage("feedback_scores is_empty");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "feedback_scores",
        operator: "is_empty",
        value: null,
      });
    });

    it("should parse is_not_empty operator for feedback scores", () => {
      const oql = new OpikQueryLanguage("feedback_scores is_not_empty");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "feedback_scores",
        operator: "is_not_empty",
        value: null,
      });
    });

    it.each([
      ["traces", "is_empty", OpikQueryLanguage.forTraces],
      ["traces", "is_not_empty", OpikQueryLanguage.forTraces],
      ["threads", "is_empty", OpikQueryLanguage.forThreads],
      ["threads", "is_not_empty", OpikQueryLanguage.forThreads],
    ])("should parse comments %s for %s", (_name, operator, factory) => {
      const parsed = factory(`comments ${operator}`).getFilterExpressions();

      expect(parsed).toEqual([
        { field: "comments", operator, value: null, type: "comments" },
      ]);
    });

    it("should parse valueless operators in complex query", () => {
      const oql = OpikQueryLanguage.forTraces(
        "tags is_not_empty and duration > 100",
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(2);
      expect(parsed![0]).toMatchObject({
        field: "tags",
        operator: "is_not_empty",
        value: null,
      });
      expect(parsed![1]).toMatchObject({
        field: "duration",
        operator: ">",
        value: "100",
      });
    });

    it("should parse multiple filters with AND", () => {
      const oql = OpikQueryLanguage.forThreads(
        'status = "active" and duration > 100',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(2);
      expect(parsed![0]).toMatchObject({
        field: "status",
        operator: "=",
        value: "active",
      });
      expect(parsed![1]).toMatchObject({
        field: "duration",
        operator: ">",
        value: "100",
      });
    });

    it("should parse usage fields", () => {
      const oql = new OpikQueryLanguage("usage.prompt_tokens > 50");
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "usage.prompt_tokens",
        operator: ">",
        value: "50",
      });
    });

    it("should handle whitespace correctly", () => {
      const oql = new OpikQueryLanguage('  name   =   "test"  ');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "name",
        operator: "=",
        value: "test",
      });
    });

    it("should handle quoted keys with spaces", () => {
      const oql = new OpikQueryLanguage('feedback_scores."My Score Name" > 5');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "feedback_scores",
        key: "My Score Name",
        operator: ">",
        value: "5",
      });
    });

    it("should handle escaped quotes in keys", () => {
      const oql = new OpikQueryLanguage('feedback_scores."Score""Name" > 5');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "feedback_scores",
        key: 'Score"Name',
        operator: ">",
        value: "5",
      });
    });

    it("should handle escaped quotes in values", () => {
      const oql = new OpikQueryLanguage('name = "say ""hi"""');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "name",
        operator: "=",
        value: 'say "hi"',
      });
    });
  });

  describe("invalid OQL expressions", () => {
    it("should throw error for unsupported field", () => {
      expect(() => {
        new OpikQueryLanguage('invalid_field = "test"');
      }).toThrow(/is not supported/);
    });

    it("should throw error for invalid value format", () => {
      expect(() => {
        new OpikQueryLanguage("name = test");
      }).toThrow(/Invalid value/);
    });

    it("should throw error for unsupported operator on field", () => {
      expect(() => {
        OpikQueryLanguage.forThreads('status >= "active"');
      }).toThrow(/Operator >= is not supported for field status/);
    });

    it("should throw error for invalid usage field", () => {
      expect(() => {
        new OpikQueryLanguage("usage.invalid_metric = 100");
      }).toThrow(/When querying usage, invalid_metric is not supported/);
    });

    it("should throw error for OR connector", () => {
      expect(() => {
        OpikQueryLanguage.forThreads('status = "active" or duration > 100');
      }).toThrow(/OR is not currently supported/);
    });

    it.each(["duration > 5 and", "duration > 5 AND", 'name = "a" and   '])(
      "should throw error for a connector with no filter after it: %s",
      (query) => {
        expect(() => new OpikQueryLanguage(query)).toThrow(
          /Incomplete filter string/
        );
      }
    );

    it("should throw error for trailing characters", () => {
      expect(() => {
        new OpikQueryLanguage('name = "test" invalid');
      }).toThrow(/trailing characters/);
    });

    it.each([
      "duration > -",
      "duration > --5",
      "duration > - 5",
      "duration > -.5",
      "usage.total_tokens > -",
    ])("should throw error for a '-' with no number after it: %s", (query) => {
      expect(() => {
        new OpikQueryLanguage(query);
      }).toThrow("Expected a number after '-' in filter value");
    });

    it.each(["duration > 5.", "duration > -5.", "metadata.version = 1."])(
      "should throw error for a decimal point with no digits after it: %s",
      (query) => {
        expect(() => {
          new OpikQueryLanguage(query);
        }).toThrow("Expected digits after decimal point in filter value");
      }
    );

    it("should throw error for missing closing quote in value", () => {
      expect(() => {
        new OpikQueryLanguage('name = "test');
      }).toThrow();
    });

    it("should throw error for missing closing quote in key", () => {
      expect(() => {
        new OpikQueryLanguage('feedback_scores."Answer Relevance < 0.8');
      }).toThrow(/Missing closing quote/);
    });

    it("should throw error for key on unsupported field", () => {
      expect(() => {
        new OpikQueryLanguage('name.key = "test"');
      }).toThrow(/is not supported, only the fields/);
    });

    it("should throw error for trace field in prompt query", () => {
      expect(() => {
        OpikQueryLanguage.forPrompts("usage.total_tokens > 100");
      }).toThrow(/is not supported/);
    });

    it("should throw error for span field in prompt query", () => {
      expect(() => {
        OpikQueryLanguage.forPrompts('model = "gpt-4"');
      }).toThrow(/is not supported/);
    });

    it.each([
      ["traces", 'comments = "x"', OpikQueryLanguage.forTraces],
      ["traces", 'comments contains "x"', OpikQueryLanguage.forTraces],
      ["threads", 'comments = "x"', OpikQueryLanguage.forThreads],
    ])(
      "should reject value operators on comments for %s: %s",
      (_name, filter, factory) => {
        expect(() => factory(filter)).toThrow(
          /is not supported for field comments/,
        );
      },
    );

    it("should reject comments for spans", () => {
      expect(() => OpikQueryLanguage.forSpans("comments is_empty")).toThrow(
        /is not supported/,
      );
    });
  });

  describe("parsedFilters JSON output", () => {
    it("should produce valid JSON string", () => {
      const oql = new OpikQueryLanguage('name = "test"');

      expect(oql.parsedFilters).toBeTruthy();
      expect(() => JSON.parse(oql.parsedFilters!)).not.toThrow();

      const parsed = JSON.parse(oql.parsedFilters!);
      expect(parsed).toHaveLength(1);
      expect(parsed[0]).toMatchObject({
        field: "name",
        operator: "=",
        value: "test",
      });
    });

    it("should return null for empty query string", () => {
      const oql = new OpikQueryLanguage("");

      expect(oql.parsedFilters).toBeNull();
      expect(oql.getFilterExpressions()).toBeNull();
    });

    it("should return null for undefined query string", () => {
      const oql = new OpikQueryLanguage();

      expect(oql.parsedFilters).toBeNull();
      expect(oql.getFilterExpressions()).toBeNull();
    });
  });

  describe("all supported fields", () => {
    const traceFields = [
      "id",
      "name",
      "start_time",
      "end_time",
      "input",
      "output",
      "tags",
      "duration",
      "thread_id",
      "total_estimated_cost",
    ];

    const spanFields = ["model", "provider", "type"];

    const threadFields = ["status", "number_of_messages", "first_message"];

    const promptFields = [
      "id",
      "name",
      "description",
      "created_by",
      "last_updated_by",
      "template_structure",
      "tags",
      "version_count",
    ];

    const promptVersionFields = [
      "id",
      "commit",
      "version_number",
      "template",
      "change_description",
      "type",
      "tags",
      "created_by",
    ];

    it.each(traceFields)('should parse trace field "%s"', (field) => {
      const operator = field === "tags" ? "contains" : "=";
      const oql = OpikQueryLanguage.forTraces(`${field} ${operator} "test"`);
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0].field).toBe(field);
    });

    it.each(spanFields)('should parse span field "%s"', (field) => {
      const oql = OpikQueryLanguage.forSpans(`${field} = "test"`);
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0].field).toBe(field);
    });

    it.each(threadFields)('should parse thread field "%s"', (field) => {
      const operator = field === "tags" ? "contains" : "=";
      const oql = OpikQueryLanguage.forThreads(`${field} ${operator} "test"`);
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0].field).toBe(field);
    });

    it.each(promptFields)('should parse prompt field "%s"', (field) => {
      const operator =
        field === "tags" ? "contains" : field === "version_count" ? ">" : "=";
      const value = field === "version_count" ? "5" : '"test"';
      const oql = OpikQueryLanguage.forPrompts(`${field} ${operator} ${value}`);
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0].field).toBe(field);
    });

    it.each(promptVersionFields)(
      'should parse prompt version field "%s"',
      (field) => {
        const operator = field === "tags" ? "contains" : "=";
        const oql = OpikQueryLanguage.forPromptVersions(
          `${field} ${operator} "test"`,
        );
        const parsed = oql.getFilterExpressions();

        expect(parsed).toHaveLength(1);
        expect(parsed![0].field).toBe(field);
      },
    );
  });

  describe("complex queries", () => {
    it("should parse query with multiple conditions", () => {
      const oql = OpikQueryLanguage.forTraces(
        'name contains "test" and thread_id = "abc123" and duration > 100',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(3);
      expect(parsed![0]).toMatchObject({
        field: "name",
        operator: "contains",
        value: "test",
      });
      expect(parsed![1]).toMatchObject({
        field: "thread_id",
        operator: "=",
        value: "abc123",
      });
      expect(parsed![2]).toMatchObject({
        field: "duration",
        operator: ">",
        value: "100",
      });
    });

    it("should parse query with mixed operators", () => {
      const oql = new OpikQueryLanguage(
        'usage.total_tokens >= 100 and total_estimated_cost < 0.5 and name != "excluded"',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(3);
      expect(parsed![0]).toMatchObject({
        field: "usage.total_tokens",
        operator: ">=",
        value: "100",
      });
      expect(parsed![1]).toMatchObject({
        field: "total_estimated_cost",
        operator: "<",
        value: "0.5",
      });
      expect(parsed![2]).toMatchObject({
        field: "name",
        operator: "!=",
        value: "excluded",
      });
    });

    it("should parse prompt queries with multiple conditions", () => {
      const oql = OpikQueryLanguage.forPrompts(
        'tags contains "production" and version_count > 1 and created_by = "user@example.com"',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(3);
      expect(parsed![0]).toMatchObject({
        field: "tags",
        operator: "contains",
        value: "production",
      });
      expect(parsed![1]).toMatchObject({
        field: "version_count",
        operator: ">",
        value: "1",
      });
      expect(parsed![2]).toMatchObject({
        field: "created_by",
        operator: "=",
        value: "user@example.com",
      });
    });

    it("should parse prompt queries with date filters", () => {
      const oql = OpikQueryLanguage.forPrompts(
        'created_at >= "2024-01-01T00:00:00Z" and template_structure = "chat"',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(2);
      expect(parsed![0]).toMatchObject({
        field: "created_at",
        operator: ">=",
        value: "2024-01-01T00:00:00Z",
      });
      expect(parsed![1]).toMatchObject({
        field: "template_structure",
        operator: "=",
        value: "chat",
      });
    });
  });

  describe("prompt version filters", () => {
    // Backend FieldType.STRING_STATE_DB — supported operators mirror
    // FilterQueryBuilder.ANALYTICS_DB_OPERATOR_MAP (no >, <, >=, <=).
    const STRING_STATE_DB_FIELDS = [
      "id",
      "commit",
      "version_number",
      "template",
      "change_description",
      "created_by",
    ] as const;

    const STRING_STATE_DB_SUPPORTED_OPS = [
      { op: "=", input: '"v3"', expected: "v3" },
      { op: "!=", input: '"v1"', expected: "v1" },
      { op: "contains", input: '"prod"', expected: "prod" },
      { op: "not_contains", input: '"debug"', expected: "debug" },
      { op: "starts_with", input: '"v"', expected: "v" },
      { op: "ends_with", input: '"0"', expected: "0" },
    ] as const;

    const STRING_STATE_DB_UNSUPPORTED_OPS = [">", "<", ">=", "<="] as const;

    describe("STRING_STATE_DB field happy paths", () => {
      const cases = STRING_STATE_DB_FIELDS.flatMap((field) =>
        STRING_STATE_DB_SUPPORTED_OPS.map(({ op, input, expected }) => ({
          field,
          op,
          input,
          expected,
        })),
      );

      it.each(cases)(
        "parses $field $op $input",
        ({ field, op, input, expected }) => {
          const oql = OpikQueryLanguage.forPromptVersions(
            `${field} ${op} ${input}`,
          );
          const parsed = oql.getFilterExpressions();

          expect(parsed).toHaveLength(1);
          expect(parsed![0]).toMatchObject({
            field,
            operator: op,
            value: expected,
          });
        },
      );
    });

    describe("STRING_STATE_DB field rejects ordering operators", () => {
      const cases = STRING_STATE_DB_FIELDS.flatMap((field) =>
        STRING_STATE_DB_UNSUPPORTED_OPS.map((op) => ({ field, op })),
      );

      it.each(cases)("rejects $field $op", ({ field, op }) => {
        expect(() => {
          OpikQueryLanguage.forPromptVersions(`${field} ${op} "v2"`);
        }).toThrow(
          new RegExp(`Operator ${op} is not supported for field ${field}`),
        );
      });
    });

    describe("non-STRING_STATE_DB field happy paths", () => {
      it.each([
        // type — ENUM-like, only = / !=
        {
          expr: 'type = "MUSTACHE"',
          field: "type",
          op: "=",
          value: "MUSTACHE",
        },
        { expr: 'type != "JINJA2"', field: "type", op: "!=", value: "JINJA2" },
        // tags — LIST_OPS
        { expr: 'tags = "prod"', field: "tags", op: "=", value: "prod" },
        { expr: 'tags != "debug"', field: "tags", op: "!=", value: "debug" },
        {
          expr: 'tags contains "prod"',
          field: "tags",
          op: "contains",
          value: "prod",
        },
        {
          expr: 'tags not_contains "debug"',
          field: "tags",
          op: "not_contains",
          value: "debug",
        },
        { expr: "tags is_empty", field: "tags", op: "is_empty", value: null },
        {
          expr: "tags is_not_empty",
          field: "tags",
          op: "is_not_empty",
          value: null,
        },
        // created_at — DATETIME_OPS
        {
          expr: 'created_at = "2024-01-01T00:00:00Z"',
          field: "created_at",
          op: "=",
          value: "2024-01-01T00:00:00Z",
        },
        {
          expr: 'created_at > "2024-01-01T00:00:00Z"',
          field: "created_at",
          op: ">",
          value: "2024-01-01T00:00:00Z",
        },
        {
          expr: 'created_at < "2024-12-31T00:00:00Z"',
          field: "created_at",
          op: "<",
          value: "2024-12-31T00:00:00Z",
        },
        {
          expr: 'created_at >= "2024-01-01T00:00:00Z"',
          field: "created_at",
          op: ">=",
          value: "2024-01-01T00:00:00Z",
        },
        {
          expr: 'created_at <= "2024-12-31T00:00:00Z"',
          field: "created_at",
          op: "<=",
          value: "2024-12-31T00:00:00Z",
        },
      ])('parses "$expr"', ({ expr, field, op, value }) => {
        const oql = OpikQueryLanguage.forPromptVersions(expr);
        const parsed = oql.getFilterExpressions();

        expect(parsed).toHaveLength(1);
        expect(parsed![0]).toMatchObject({ field, operator: op, value });
      });
    });

    describe("non-STRING_STATE_DB field rejections", () => {
      it.each([
        // type — only = / != allowed
        { field: "type", op: "contains", value: '"X"' },
        { field: "type", op: "not_contains", value: '"X"' },
        { field: "type", op: "starts_with", value: '"X"' },
        { field: "type", op: "ends_with", value: '"X"' },
        { field: "type", op: ">", value: '"X"' },
        { field: "type", op: "<", value: '"X"' },
        { field: "type", op: ">=", value: '"X"' },
        { field: "type", op: "<=", value: '"X"' },
        // tags — no ordering or prefix/suffix operators
        { field: "tags", op: ">", value: '"x"' },
        { field: "tags", op: "<", value: '"x"' },
        { field: "tags", op: ">=", value: '"x"' },
        { field: "tags", op: "<=", value: '"x"' },
        { field: "tags", op: "starts_with", value: '"x"' },
        { field: "tags", op: "ends_with", value: '"x"' },
        // created_at — only equality + ordering, no string ops or !=
        { field: "created_at", op: "!=", value: '"2024"' },
        { field: "created_at", op: "contains", value: '"2024"' },
        { field: "created_at", op: "not_contains", value: '"2024"' },
        { field: "created_at", op: "starts_with", value: '"2024"' },
        { field: "created_at", op: "ends_with", value: '"2024"' },
      ])("rejects $field $op", ({ field, op, value }) => {
        expect(() => {
          OpikQueryLanguage.forPromptVersions(`${field} ${op} ${value}`);
        }).toThrow(
          new RegExp(`Operator ${op} is not supported for field ${field}`),
        );
      });
    });

    describe("version_number", () => {
      it.each([
        // Ordering operators — STRING_STATE_DB has no entries for these.
        { op: ">", value: '"v2"' },
        { op: "<", value: '"v2"' },
        { op: ">=", value: '"v2"' },
        { op: "<=", value: '"v2"' },
        // Emptiness operators — only valid on LIST_OPS / FEEDBACK_SCORES_OPS.
        { op: "is_empty", value: "" },
        { op: "is_not_empty", value: "" },
        // Membership operators — only valid on ENUM_OPS.
        { op: "in", value: '("v1", "v2")' },
        { op: "not_in", value: '("v1")' },
      ])("rejects version_number $op", ({ op, value }) => {
        expect(() => {
          OpikQueryLanguage.forPromptVersions(
            `version_number ${op}${value ? " " + value : ""}`,
          );
        }).toThrow(
          new RegExp(
            `Operator ${op} is not supported for field version_number`,
          ),
        );
      });

      it.each([
        { op: "=", input: '"v3"', expected: "v3" },
        { op: "!=", input: '"v1"', expected: "v1" },
        { op: "contains", input: '"v"', expected: "v" },
        { op: "not_contains", input: '"draft"', expected: "draft" },
        { op: "starts_with", input: '"v1."', expected: "v1." },
        { op: "ends_with", input: '"-rc"', expected: "-rc" },
      ])("parses version_number $op $input", ({ op, input, expected }) => {
        const oql = OpikQueryLanguage.forPromptVersions(
          `version_number ${op} ${input}`,
        );
        const parsed = oql.getFilterExpressions();

        expect(parsed).toHaveLength(1);
        expect(parsed![0]).toMatchObject({
          field: "version_number",
          operator: op,
          value: expected,
        });
      });
    });

    describe("metadata and complex queries", () => {
      it("parses metadata with nested key", () => {
        const oql = OpikQueryLanguage.forPromptVersions(
          'metadata.environment = "prod"',
        );
        const parsed = oql.getFilterExpressions();

        expect(parsed).toHaveLength(1);
        expect(parsed![0]).toMatchObject({
          field: "metadata",
          key: "environment",
          operator: "=",
          value: "prod",
        });
      });

      it("parses multiple conditions chained with AND", () => {
        const oql = OpikQueryLanguage.forPromptVersions(
          'version_number = "v3" and tags contains "production" and created_at >= "2024-01-01T00:00:00Z"',
        );
        const parsed = oql.getFilterExpressions();

        expect(parsed).toHaveLength(3);
        expect(parsed![0]).toMatchObject({
          field: "version_number",
          operator: "=",
          value: "v3",
        });
        expect(parsed![1]).toMatchObject({
          field: "tags",
          operator: "contains",
          value: "production",
        });
        expect(parsed![2]).toMatchObject({
          field: "created_at",
          operator: ">=",
          value: "2024-01-01T00:00:00Z",
        });
      });

      it("returns null for empty prompt version query", () => {
        const oql = OpikQueryLanguage.forPromptVersions("");
        expect(oql.parsedFilters).toBeNull();
        expect(oql.getFilterExpressions()).toBeNull();
      });
    });
  });

  describe("in / not_in operators", () => {
    it("should parse in operator on enum field (trace)", () => {
      const oql = OpikQueryLanguage.forTraces(
        'environment in ("prod", "staging")',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "environment",
        operator: "in",
        value: "prod,staging",
      });
    });

    it("should parse not_in operator on enum field (trace)", () => {
      const oql = OpikQueryLanguage.forTraces('environment not_in ("debug")');
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "environment",
        operator: "not_in",
        value: "debug",
      });
    });

    it("should parse in operator chained with AND", () => {
      const oql = OpikQueryLanguage.forTraces(
        'environment in ("a", "b") and input contains "hello"',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(2);
      expect(parsed![0]).toMatchObject({
        field: "environment",
        operator: "in",
        value: "a,b",
      });
      expect(parsed![1]).toMatchObject({
        field: "input",
        operator: "contains",
        value: "hello",
      });
    });

    it("should parse in operator on enum field (span)", () => {
      const oql = OpikQueryLanguage.forSpans(
        'environment in ("debug", "prod")',
      );
      const parsed = oql.getFilterExpressions();

      expect(parsed).toHaveLength(1);
      expect(parsed![0]).toMatchObject({
        field: "environment",
        operator: "in",
        value: "debug,prod",
      });
    });

    it("should throw error when in operator value is not an array", () => {
      expect(() => {
        OpikQueryLanguage.forTraces('environment in "prod"');
      }).toThrow(/Expected array value starting with '\('/);
    });

    it("should throw error for unterminated array", () => {
      expect(() => {
        OpikQueryLanguage.forTraces('environment in ("unterminated"');
      }).toThrow(/Unterminated array value/);
    });

    it("should throw error for unquoted array element", () => {
      expect(() => {
        OpikQueryLanguage.forTraces("environment in (unquoted)");
      }).toThrow(/Array elements must be quoted strings/);
    });

    it("should throw error for empty array in in operator", () => {
      expect(() => {
        OpikQueryLanguage.forTraces("environment in ()");
      }).toThrow(/Expected at least one item/);
    });

    it("should throw error for empty array in not_in operator", () => {
      expect(() => {
        OpikQueryLanguage.forTraces("environment not_in ()");
      }).toThrow(/Expected at least one item/);
    });

    it("should throw error when a single array element contains a comma", () => {
      // The backend splits on comma to recover individual values, so a comma
      // inside a value cannot be represented — reject it early with a clear message.
      expect(() => {
        OpikQueryLanguage.forTraces('environment in ("hello,world")');
      }).toThrow(/Array element values cannot contain commas/);
    });

    it("should throw error when any array element in a multi-item array contains a comma", () => {
      expect(() => {
        OpikQueryLanguage.forTraces('environment in ("a,b", "c")');
      }).toThrow(/Array element values cannot contain commas/);
    });
  });
});
