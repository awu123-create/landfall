import { HttpResponse } from "msw";

export const mockTraceId = "mock-trace-id";
export const ENVELOPED_HEADER = "x-landfall-enveloped";

export interface SuccessEnvelope<T> {
  code: 0;
  message: string;
  data: T;
  traceId: string;
}

export interface ErrorEnvelope {
  code: number;
  message: string;
  data: null;
  traceId: string;
}

export function mockSuccess<T>(data: T, status = 200, traceId = mockTraceId) {
  const envelope: SuccessEnvelope<T> = {
    code: 0,
    message: "OK",
    data,
    traceId,
  };
  return HttpResponse.json(envelope, {
    status,
    headers: {
      "x-trace-id": traceId,
      [ENVELOPED_HEADER]: "1",
    },
  });
}

export function mockVoidSuccess(status = 200, traceId = mockTraceId) {
  return mockSuccess<null>(null, status, traceId);
}

export function mockError(
  httpStatus: number,
  code: number,
  message: string,
  traceId = mockTraceId,
) {
  const envelope: ErrorEnvelope = {
    code,
    message,
    data: null,
    traceId,
  };
  return HttpResponse.json(envelope, {
    status: httpStatus,
    headers: {
      "x-trace-id": traceId,
      [ENVELOPED_HEADER]: "1",
    },
  });
}
