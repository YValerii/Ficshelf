import { Routes } from '@angular/router';

import { LibraryPageComponent } from './pages/library/library-page.component';

export const routes: Routes = [
  { path: '', component: LibraryPageComponent },
  // Loaded on first visit: most sessions never open the history.
  { path: 'history', loadComponent: () => import('./pages/history/history-page.component').then((m) => m.HistoryPageComponent) },
  { path: '**', redirectTo: '' }
];
