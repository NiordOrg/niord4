import { HttpClient, HttpParams, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { appConfig } from '../../app.config';
import { APP_CONFIG } from '../config/app-config.token';
import { AuthService } from '../auth/services/auth.service';
import { DomainFacade } from '../domain/facades/domain.facade';
import { strictQueryInterceptor } from './strict-query.interceptor';

describe('strictQueryInterceptor', () => {
  let http: HttpClient;
  let backend: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([strictQueryInterceptor])),
        provideHttpClientTesting(),
        { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord' } },
      ],
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
  });

  afterEach(() => backend.verify());

  it('sends a semicolon in a value encoded, whichever way the parameters were given', () => {
    http.get('/rest/messages/search', { params: new HttpParams().set('query', 'a;b') }).subscribe();
    http.get('/rest/tags/search', { params: { name: 'a;b' } }).subscribe();

    backend.expectOne('/rest/messages/search?query=a%3Bb').flush({});
    backend.expectOne('/rest/tags/search?name=a%3Bb').flush([]);
  });

  it('encodes every sign with a meaning in an address, and keeps repeated keys and their order', () => {
    const params = new HttpParams({ fromString: 'status=A&status=B' })
      .append('query', 'x=1?/@:$,+& æ')
      .append('lang', 'en');
    http.get('/rest/messages/search', { params }).subscribe();

    const request = backend.expectOne((r) => r.url === '/rest/messages/search').request;
    expect(request.urlWithParams).toBe(
      '/rest/messages/search?status=A&status=B&query=x%3D1%3F%2F%40%3A%24%2C%2B%26%20%C3%A6&lang=en',
    );
    expect(request.params.getAll('status')).toEqual(['A', 'B']);
    expect(request.params.get('query')).toBe('x=1?/@:$,+& æ');
  });

  it('leaves a request without parameters, and one to another server, as it is', () => {
    http.get('/rest/tags/search?name=a%3Bb').subscribe();
    http.get('https://tiles.example/map', { params: { bbox: '1,2,3,4' } }).subscribe();

    backend.expectOne('/rest/tags/search?name=a%3Bb').flush([]);
    backend.expectOne('https://tiles.example/map?bbox=1,2,3,4').flush({});
  });
});

describe('the application', () => {
  it('sends its requests through the interceptor', () => {
    // Of the application's providers only the HTTP client's: the others start the whole application.
    const ofHttpClient = appConfig.providers.filter((provider) =>
      (provider as { ɵproviders?: unknown[] }).ɵproviders?.includes(HttpClient),
    );
    expect(ofHttpClient.length).toBe(1);
    TestBed.configureTestingModule({
      providers: [
        ...ofHttpClient,
        provideHttpClientTesting(),
        { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord' } },
        { provide: AuthService, useValue: { isAuthenticated: () => false } },
        { provide: DomainFacade, useValue: { sessionDomain: () => undefined } },
      ],
    });
    TestBed.inject(HttpClient)
      .get('/rest/x', { params: { q: 'a;b' } })
      .subscribe();
    TestBed.inject(HttpTestingController).expectOne('/rest/x?q=a%3Bb');
  });
});
