import { AuthStore } from './auth/store.js';
import { loadConfig, paths } from './config.js';

/** Run on the server when the password is forgotten: docker compose exec app node dist/reset-password.js */
const auth = new AuthStore(paths(loadConfig()).server);
auth.forgetPassword();
auth.close();
console.log('Password removed. Restart the app, then use the new setup code from its log.');
