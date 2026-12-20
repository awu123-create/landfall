import type { RequestHandler } from "msw";
import {
  getAdminCommentsMock,
  getAdminPostsMock,
  getAdminRbacMock,
  getAdminTagsMock,
  getAdminUsersMock,
  getAiMock,
  getAuthMock,
  getInteractionMock,
  getMediaMock,
  getModerationMock,
  getMyPostMock,
  getPostMock,
  getPublicHealthMock,
  getPublicPostMock,
  getPublicTagMock,
  getSocialMock,
  getStatMock,
} from "./generated/index.msw";

export function createGeneratedHandlers(): RequestHandler[] {
  return [
    ...getAdminCommentsMock(),
    ...getAdminPostsMock(),
    ...getAdminRbacMock(),
    ...getAdminTagsMock(),
    ...getAdminUsersMock(),
    ...getAiMock(),
    ...getAuthMock(),
    ...getInteractionMock(),
    ...getMediaMock(),
    ...getModerationMock(),
    ...getMyPostMock(),
    ...getPostMock(),
    ...getPublicHealthMock(),
    ...getPublicPostMock(),
    ...getPublicTagMock(),
    ...getSocialMock(),
    ...getStatMock(),
  ];
}

export const generatedHandlers: RequestHandler[] = createGeneratedHandlers();
