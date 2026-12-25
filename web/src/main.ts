import { createApp } from './app.js';
import { startBackups } from './backup.js';
import { loadConfig } from './config.js';
import { Context } from './context.js';

process.umask(0o077); // Everything written here is private to this user.
const config = loadConfig();
const context = new Context(config);
context.engine(); // Reads the ledger now, so that a large one does not keep the first visitor waiting.
const server = createApp(context).listen({ port: config.port, ...(config.host !== null && { host: config.host }) }, () => {
  console.log(`My Expenses is ready on port ${config.port}, for ${config.origin}`);
  if (context.auth.setupCode !== null)
    console.log(
      `\n  Setup code: ${context.auth.setupCode}\n  Open ${config.origin}/setup and enter it to choose your password.\n`,
    );
});
const stopBackups = startBackups(context);

const stop = (): void => {
  stopBackups();
  server.close(() => {
    context.close();
    process.exit(0);
  });
  server.closeIdleConnections();
  setTimeout(() => process.exit(1), 8000).unref();
};
process.on('SIGTERM', stop);
process.on('SIGINT', stop);
