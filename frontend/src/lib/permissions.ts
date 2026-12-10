/** Permission codes as seeded in V2__reference_data.sql. The API enforces them; the UI only hides what would be refused. */
export const Permission = {
  TransactionRead: 'TRANSACTION_READ',
  TransactionCreate: 'TRANSACTION_CREATE',
  TransactionRecover: 'TRANSACTION_RECOVER',
  SimulationScenario: 'SIMULATION_SCENARIO',
  EventRead: 'EVENT_READ',
  EventReplay: 'EVENT_REPLAY',
  ServiceRead: 'SERVICE_READ',
  ServiceConfigure: 'SERVICE_CONFIGURE',
  AlertRead: 'ALERT_READ',
  AlertManage: 'ALERT_MANAGE',
  AnalyticsRead: 'ANALYTICS_READ',
  AuditRead: 'AUDIT_READ',
  UserManage: 'USER_MANAGE',
} as const;

export type Permission = (typeof Permission)[keyof typeof Permission];

export const roleLabels: Record<string, string> = {
  ADMINISTRATOR: 'Administrator',
  OPERATIONS_ENGINEER: 'Operations engineer',
  ANALYST: 'Analyst',
  VIEWER: 'Viewer',
};
