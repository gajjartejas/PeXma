import { Router } from 'express';
import type { Web } from '../web/http.js';
import { accountRoutes } from './accounts.js';
import { agentPages } from './agents.js';
import { attachmentRoutes } from './attachments.js';
import { expenseRoutes } from './expenses.js';
import { exportRoutes } from './export.js';
import { historyRoutes } from './history.js';
import { homeRoutes } from './home.js';
import { libraryRoutes } from './library.js';
import { analyticsRoutes, budgetRoutes, recurringRoutes } from './planning.js';
import { purchaseRoutes } from './purchase.js';
import { settingsRoutes } from './settings.js';
import { transactionRoutes } from './transactions.js';

export function pages(web: Web): Router {
  const router = Router();
  homeRoutes(web, router);
  purchaseRoutes(web, router); // Before expense details, so that /expenses/new is not taken for an ID.
  expenseRoutes(web, router);
  accountRoutes(web, router);
  transactionRoutes(web, router);
  attachmentRoutes(web, router);
  analyticsRoutes(web, router);
  budgetRoutes(web, router);
  recurringRoutes(web, router);
  libraryRoutes(web, router);
  historyRoutes(web, router);
  exportRoutes(web, router);
  agentPages(web, router);
  settingsRoutes(web, router);
  return router;
}
