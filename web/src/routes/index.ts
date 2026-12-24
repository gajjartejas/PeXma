import { Router } from 'express';
import type { Web } from '../web/http.js';
import { accountRoutes } from './accounts.js';
import { attachmentRoutes } from './attachments.js';
import { expenseRoutes } from './expenses.js';
import { homeRoutes } from './home.js';
import { purchaseRoutes } from './purchase.js';
import { transactionRoutes } from './transactions.js';

export function pages(web: Web): Router {
  const router = Router();
  homeRoutes(web, router);
  purchaseRoutes(web, router); // Before expense details, so that /expenses/new is not taken for an ID.
  expenseRoutes(web, router);
  accountRoutes(web, router);
  transactionRoutes(web, router);
  attachmentRoutes(web, router);
  return router;
}
