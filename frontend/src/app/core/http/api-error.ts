export interface ApiError {
  success: false;
  code: string;
  message: string;
  correlationId: string;
  timestamp: string;
  fieldErrors: ReadonlyArray<{ field: string; message: string }>;
}
