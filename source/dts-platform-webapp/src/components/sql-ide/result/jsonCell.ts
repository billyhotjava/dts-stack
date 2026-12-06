export function isJsonColumn(dataType: string): boolean {
  return /^(json|jsonb)$/i.test(dataType);
}

export const MAX_FORMATTED_JSON_LENGTH = 64_000;

/** Format the source tokens directly, preserving integer and decimal precision. */
export function formatJsonText(text: string): string {
  const tokens = text.match(/"(?:[^"\\]|\\[\s\S])*"|[{}\[\],:]|[^\s{}\[\],:"]+/g);
  if (!tokens) return text;
  let depth = 0;
  const indent = () => `\n${"  ".repeat(Math.min(depth, 40))}`;
  return tokens.map((token, index) => {
    switch (token) {
      case "{":
      case "[":
        depth++;
        return token + (tokens[index + 1] === "}" || tokens[index + 1] === "]" ? "" : indent());
      case "}":
      case "]":
        depth = Math.max(0, depth - 1);
        return (tokens[index - 1] === "{" || tokens[index - 1] === "[" ? "" : indent()) + token;
      case ",":
        return token + indent();
      case ":":
        return ": ";
      default:
        return token;
    }
  }).join("");
}
