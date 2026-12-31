import { HttpParams, type HttpInterceptorFn, type HttpParameterCodec } from '@angular/common/http';

import { isNiordBackendRequest } from './backend-prefixes';

/**
 * Query encoding without the exceptions of Angular's default codec, which leaves `; = ? / @ : $ ,` as
 * they are. A bare `;` does not survive the way: a proxy in front of the backend may read it as `&`,
 * and the rest of the value is then lost.
 */
const STRICT_QUERY_CODEC: HttpParameterCodec = {
  encodeKey: encodeURIComponent,
  encodeValue: encodeURIComponent,
  decodeKey: decodeURIComponent,
  decodeValue: decodeURIComponent,
};

/**
 * Sends the query parameters of every backend request encoded in full ({@link STRICT_QUERY_CODEC}), so
 * a typed text arrives as it was typed. Here and not in each service: Angular's default codec, which
 * every `HttpParams` and every plain `params` record starts with, leaves a `;` bare.
 */
export const strictQueryInterceptor: HttpInterceptorFn = (req, next) => {
  const keys = req.params.keys();
  if (keys.length === 0 || !isNiordBackendRequest(req.url)) {
    return next(req);
  }
  let params = new HttpParams({ encoder: STRICT_QUERY_CODEC });
  for (const key of keys) {
    for (const value of req.params.getAll(key) ?? []) {
      params = params.append(key, value);
    }
  }
  return next(req.clone({ params }));
};
