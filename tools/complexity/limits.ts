/** What a function and a React component are held to. No option changes these. */
export const LIMITS = {
  cognitive: 15,
  "jsx-depth": 9,
  "interface-width": 10,
  "boolean-props": 3,
  "state-density": 7,
  "branch-weight": 2,
} as const;

export type Metric = keyof typeof LIMITS;
