import { Router } from 'express';
import { html } from '../views/html.js';
import { page } from '../views/layout.js';
import type { Web } from '../web/http.js';

export function pages(web: Web): Router {
  const router = Router();
  web.get(router, '/', (view) => page(view, { title: 'My Expenses', tab: 'home', body: html`` }));
  return router;
}
