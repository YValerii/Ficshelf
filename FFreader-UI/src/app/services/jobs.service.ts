import { HttpClient, HttpParams } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { environment } from '../../environments/environment';
import { PageResponse } from '../models/fanfic.model';
import { FailedSummary, HistoryQuery, JobRun, QueueStatus, Retried, RetryRequest } from '../models/jobs.model';

/** The job history, and retrying what failed. */
@Injectable({ providedIn: 'root' })
export class JobsService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = `${environment.apiBaseUrl}/jobs`;

  history(query: HistoryQuery): Observable<PageResponse<JobRun>> {
    let params = new HttpParams().set('page', query.page).set('size', query.size);
    query.type.forEach((t) => (params = params.append('type', t)));
    query.outcome.forEach((o) => (params = params.append('outcome', o)));
    if (query.q.trim()) {
      params = params.set('q', query.q.trim());
    }
    return this.http.get<PageResponse<JobRun>>(`${this.baseUrl}/history`, { params });
  }

  clearHistory(): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/history`);
  }

  queue(): Observable<QueueStatus> {
    return this.http.get<QueueStatus>(`${this.baseUrl}/queue`);
  }

  failedSummary(): Observable<FailedSummary> {
    return this.http.get<FailedSummary>(`${this.baseUrl}/failed`);
  }

  retryFailed(request: RetryRequest): Observable<Retried> {
    return this.http.post<Retried>(`${this.baseUrl}/retry-failed`, request);
  }
}
