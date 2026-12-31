import { HttpErrorResponse } from '@angular/common/http';

import { refusalReason } from './refusal-reason';

/**
 * The detail of the backend's 413 for an upload above its own limit: Spring's fixed sentence
 * (`MaxUploadSizeExceededException`), which does not name the limit.
 */
const OVER_THE_UPLOAD_LIMIT = 'Maximum upload size exceeded';

/**
 * Whether an upload was refused because the file is above the size limit, which
 * `shared.fileUpload.tooLarge` names. The proxy in front of the server refuses such a file with a
 * page and no reason; where no proxy does, the server refuses it with a sentence that leaves the
 * limit out. Any other 413, such as too many files, has the server's own reason to show.
 */
export function overUploadLimit(error: unknown): boolean {
  if (!(error instanceof HttpErrorResponse) || error.status !== 413) {
    return false;
  }
  const detail = refusalReason(error);
  return detail === undefined || detail === OVER_THE_UPLOAD_LIMIT;
}
