/** How Daily groups a day's open issues. Kept apart from the date rules so the UI store can name it. */
export const DAILY_GROUPINGS = ['project', 'status', 'none'] as const
export type DailyGrouping = (typeof DAILY_GROUPINGS)[number]
export const DAILY_GROUPING_LABEL: Record<DailyGrouping, string> = { project: 'Project', status: 'Status', none: 'None' }
