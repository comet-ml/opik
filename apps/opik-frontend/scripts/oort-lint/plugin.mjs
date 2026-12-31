// Not after a letter, "/", "}" or "&": those are link anchors and HTML entities.
export const HEX =
  /(?<![\w/}&])#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{3,4})\b/g;
// Leaves out hex colors such as bg-[#89deff], which HEX already reports.
export const ARBITRARY =
  /\b(?:text|bg|border|fill|stroke|(?:min-|max-)?[wh]|p[xytrbl]?|m[xytrbl]?|gap|rounded|leading)-\[(?!var\(|calc\(|min\(|--|#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{3,4})\])(?![^\]\s]*var\()[^\]\s]*\]?/g;
export const LIGHT_SLATE = /text-light-slate/g;
const SOMETHING_WENT_WRONG = /^Something went wrong/;
const WRONG_TERMS = [
  [/LLM[- ]as[- ]a[- ]judge/gi, '"LLM as a Judge"'],
  [/Agent insights/gi, '"Diagnostics"'],
  [/Add record/gi, '"item", not "record"'],
];
// "LLM as a Judge" is the glossary term itself, and an all-lowercase
// hyphenated match is a URL or anchor slug, not text a user reads.
const ALLOWED_TERM = /^(?:LLM as a Judge|[a-z]+(?:-[a-z]+)+)$/;

const USE_WHEN_ROW = 'the component in its "Use when" row in components.md';
const REMOVED = {
  TokenCount: USE_WHEN_ROW,
  TimeRangeToggle: USE_WHEN_ROW,
  GitHubCallout: USE_WHEN_ROW,
  DataTableEmptyState: "DataTableNoData",
  ConfigurationVersionTag: USE_WHEN_ROW,
};

const OUTGOING = [
  ["/Loader/Loader", "Loader", "Skeleton"],
  ["/ui/sheet", "Sheet", "ResizableSidePanel"],
  ["/SideDialog/SideDialog", "SideDialog", "ResizableSidePanel"],
  ["/MorphDialog/MorphDialog", "MorphDialog", "ResizableSidePanel"],
];

const RAW_ELEMENTS = {
  button: "Button from @/ui/button",
  table: "DataTable from @/shared/DataTable/DataTable",
};

const BROWSER_GLOBALS = new Set(["window", "globalThis", "self"]);
const EQUALITY = new Set(["===", "!==", "==", "!="]);
const MODULE_PARENTS = new Set([
  "ImportDeclaration",
  "ExportNamedDeclaration",
  "ExportAllDeclaration",
  "ImportExpression",
  "TSExternalModuleReference",
]);

function isModuleSource(node) {
  return MODULE_PARENTS.has(node.parent?.type) && node.parent.source === node;
}

function isTypeOnly(node) {
  return node.parent?.type === "TSLiteralType";
}

function isCodeValue(node) {
  const parent = node.parent;
  if (!parent) return false;
  switch (parent.type) {
    case "BinaryExpression":
      return EQUALITY.has(parent.operator);
    case "SwitchCase":
      return parent.test === node;
    case "Property":
    case "TSPropertySignature":
      return parent.key === node;
    case "MemberExpression":
      return parent.property === node;
    default:
      return false;
  }
}

function isPlaceholder(node) {
  const parent = node.parent;
  return parent?.type === "JSXAttribute" && parent.name?.name === "placeholder";
}

function onStrings(handler) {
  return {
    Literal(node) {
      if (typeof node.value === "string") handler(node);
    },
    TemplateElement: handler,
  };
}

function reportMatches(context, node, regex, message, allowed = null) {
  const sourceCode = context.sourceCode;
  const start = node.range[0];
  for (const match of sourceCode.getText(node).matchAll(regex)) {
    if (allowed?.test(match[0])) continue;
    context.report({
      message: message(match[0]),
      loc: {
        start: sourceCode.getLocFromIndex(start + match.index),
        end: sourceCode.getLocFromIndex(start + match.index + match[0].length),
      },
    });
  }
}

function importedName(specifier) {
  if (specifier.type === "ImportDefaultSpecifier") return "default";
  if (specifier.type === "ImportNamespaceSpecifier") return "*";
  return specifier.imported.name ?? specifier.imported.value;
}

const hexColor = {
  create(context) {
    return onStrings((node) => {
      if (isModuleSource(node) || isTypeOnly(node) || isPlaceholder(node))
        return;
      reportMatches(
        context,
        node,
        HEX,
        (hex) => `Hand-written color ${hex}. Use a token from tokens.md.`,
      );
    });
  },
};

const arbitraryValue = {
  create(context) {
    return onStrings((node) => {
      if (isModuleSource(node) || isTypeOnly(node)) return;
      reportMatches(
        context,
        node,
        ARBITRARY,
        (value) =>
          `One-off Tailwind value ${value}. Use a token or a value from the scale, see tokens.md.`,
      );
    });
  },
};

const lightSlateText = {
  create(context) {
    return onStrings((node) => {
      if (isModuleSource(node) || isTypeOnly(node)) return;
      reportMatches(
        context,
        node,
        LIGHT_SLATE,
        () => "Low-contrast text. Use text-muted-slate.",
      );
    });
  },
};

const rawElement = {
  create(context) {
    return {
      JSXOpeningElement(node) {
        const name = node.name.type === "JSXIdentifier" ? node.name.name : null;
        if (!Object.hasOwn(RAW_ELEMENTS, name)) return;
        context.report({
          node: node.name,
          message: `HTML <${name}> instead of a component. Use ${RAW_ELEMENTS[name]}.`,
        });
      },
    };
  },
};

const removedComponent = {
  create(context) {
    return {
      ImportDeclaration(node) {
        const lastSegment = node.source.value.split("/").pop();
        for (const specifier of node.specifiers) {
          const name = importedName(specifier);
          const component = Object.hasOwn(REMOVED, name)
            ? name
            : name === "default" && Object.hasOwn(REMOVED, lastSegment)
              ? lastSegment
              : null;
          if (!component) continue;
          context.report({
            node: specifier,
            message: `${component} is no longer used and will be removed. Use ${REMOVED[component]}.`,
          });
        }
      },
    };
  },
};

const outgoingComponent = {
  create(context) {
    return {
      ImportDeclaration(node) {
        const source = node.source.value.replace(/^@\//, "/");
        const outgoing = OUTGOING.find(([path]) => source.endsWith(path));
        if (!outgoing) return;
        const [, component, replacement] = outgoing;
        for (const specifier of node.specifiers) {
          const name = importedName(specifier);
          if (name !== component && name !== "default") continue;
          context.report({
            node: specifier,
            message: `${component} is on its way out. Use ${replacement} instead.`,
          });
        }
      },
    };
  },
};

function isDeclared(context, node) {
  let scope = context.sourceCode.getScope(node);
  while (scope) {
    if (scope.set.get(node.name)?.defs.length) return true;
    scope = scope.upper;
  }
  return false;
}

const browserDialog = {
  create(context) {
    return {
      CallExpression(node) {
        const callee = node.callee;
        const isGlobal =
          callee.type === "Identifier" &&
          callee.name === "confirm" &&
          !isDeclared(context, callee);
        const isOnWindow =
          callee.type === "MemberExpression" &&
          !callee.computed &&
          callee.property.name === "confirm" &&
          callee.object.type === "Identifier" &&
          BROWSER_GLOBALS.has(callee.object.name);
        if (!isGlobal && !isOnWindow) return;
        context.report({
          node: callee,
          message: "Browser confirm() instead of a dialog. Use ConfirmDialog.",
        });
      },
    };
  },
};

const VAGUE_MESSAGE =
  "Error message that says nothing. Name what failed and the next step, see glossary.md.";

const vagueError = {
  create(context) {
    return {
      Literal(node) {
        if (typeof node.value !== "string") return;
        if (isModuleSource(node) || isTypeOnly(node) || isCodeValue(node))
          return;
        if (node.value === "Error" || SOMETHING_WENT_WRONG.test(node.value)) {
          context.report({ node, message: VAGUE_MESSAGE });
        }
      },
      TemplateLiteral(node) {
        if (isCodeValue(node)) return;
        const first = node.quasis[0].value.cooked ?? node.quasis[0].value.raw;
        const whole = node.quasis.length === 1 && first === "Error";
        if (whole || SOMETHING_WENT_WRONG.test(first)) {
          context.report({ node, message: VAGUE_MESSAGE });
        }
      },
      JSXText(node) {
        const text = node.value.trim();
        if (text !== "Error" && !SOMETHING_WENT_WRONG.test(text)) return;
        const sourceCode = context.sourceCode;
        const raw = sourceCode.getText(node);
        const start = node.range[0] + raw.length - raw.trimStart().length;
        context.report({
          message: VAGUE_MESSAGE,
          loc: {
            start: sourceCode.getLocFromIndex(start),
            end: sourceCode.getLocFromIndex(start + raw.trim().length),
          },
        });
      },
    };
  },
};

const wrongTerm = {
  create(context) {
    const check = (node) => {
      if (isModuleSource(node) || isTypeOnly(node) || isCodeValue(node)) return;
      if (node.type === "Literal" && node.value === "NA") {
        context.report({
          node,
          message: '"NA" is not a glossary term. Say "N/A", see glossary.md.',
        });
        return;
      }
      for (const [regex, term] of WRONG_TERMS) {
        reportMatches(
          context,
          node,
          regex,
          (found) =>
            `"${found}" is not a glossary term. Say ${term}, see glossary.md.`,
          ALLOWED_TERM,
        );
      }
    };
    return { ...onStrings(check), JSXText: check };
  },
};

export default {
  meta: { name: "oort" },
  rules: {
    "hex-color": hexColor,
    "arbitrary-value": arbitraryValue,
    "raw-element": rawElement,
    "removed-component": removedComponent,
    "outgoing-component": outgoingComponent,
    "browser-dialog": browserDialog,
    "vague-error": vagueError,
    "light-slate-text": lightSlateText,
    "wrong-term": wrongTerm,
  },
};
