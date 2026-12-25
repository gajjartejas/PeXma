import { z } from 'zod';
import { FILE_STATUS } from '../src/agent/files.js';
import { filesBody } from '../src/agent/routes.js';
import { importSchema } from '../src/agent/rows.js';
import { DOCUMENT_TAG } from '../src/db/model.js';
import { request } from './agent-scenario.js';

/**
 * The description of the agent API in OpenAPI 3.1, for Swagger and the like. It is made from what the server itself says
 * about its tools and from calls that the tests really made, so it cannot promise anything else.
 */

type Json = Record<string, unknown>;
export interface Tool {
  readonly name: string;
  readonly title?: string | undefined;
  readonly description?: string | undefined;
  readonly inputSchema: Json;
  readonly annotations?:
    | { readonly readOnlyHint?: boolean | undefined; readonly destructiveHint?: boolean | undefined }
    | undefined;
}
export interface Shown {
  readonly args: Json;
  readonly answer: Json;
  readonly refusal?: Json;
}

/** The tools by what they are for. Swagger shows them in this order. */
export const GROUPS: Readonly<Record<string, { readonly about: string; readonly tools: readonly string[] }>> = {
  'Ask and read': {
    about:
      'Questions about the ledger. These change nothing, and an agent that may only read has just these and the other reading tools.',
    tools: [
      'get_overview',
      'get_report',
      'search_transactions',
      'get_transaction',
      'get_upcoming',
      'get_balances',
      'list_records',
      'read_document',
    ],
  },
  Import: {
    about: 'Entering statements, orders and payment apps. Each payment counts once, however many files show it.',
    tools: [
      'get_import_guide',
      'import_file',
      'get_import_status',
      'list_import_files',
      'mark_files',
      'list_open_lines',
      'resolve_open_lines',
      'retry_open_lines',
      'undo_import',
      'get_upload_access',
    ],
  },
  Transactions: {
    about: 'Correcting, sorting and joining what is there. Nothing is ever deleted.',
    tools: [
      'list_uncategorized',
      'update_transactions',
      'split_purchase',
      'add_items',
      'correct_amount',
      'link_transactions',
      'suggest_matches',
      'join_transfer',
      'merge_duplicates',
      'cancel_transactions',
    ],
  },
  Records: {
    about: 'Accounts, categories, merchants, budgets and schedules.',
    tools: [
      'save_account',
      'save_category',
      'save_merchant',
      'save_payment_method',
      'save_budget',
      'save_recurring',
      'record_balance',
      'archive_record',
    ],
  },
  Documents: {
    about: 'Bills, invoices, statements and product pages.',
    tools: ['add_text_document', 'tag_documents', 'attach_documents'],
  },
};

const ref = (name: string, kind = 'schemas') => ({ $ref: `#/components/${kind}/${name}` });
const pascal = (name: string): string => name.replace(/(^|_)([a-z])/g, (_all, _before, letter: string) => letter.toUpperCase());
const asJson = (schema: unknown, description?: string, example?: unknown) => ({
  ...(description !== undefined && { description }),
  content: { 'application/json': { schema, ...(example !== undefined && { example }) } },
});
const form = (properties: Json, required: string[]) => ({
  required: true,
  content: { 'application/x-www-form-urlencoded': { schema: { type: 'object', properties, required } } },
});
const text = (description: string, more: Json = {}) => ({ type: 'string', description, ...more });
const withoutDialect = ({ $schema: _dialect, ...schema }: Json): Json => schema;
const inputOf = (schema: z.ZodType): Json => withoutDialect(z.toJSONSchema(schema, { io: 'input' }) as Json);

/** A tool answers with JSON inside a text. Here it is readable. */
function readable(answer: Json): string {
  const content = (answer['result'] as { content: { text: string }[] } | undefined)?.content ?? [];
  return content
    .map(({ text: one }) =>
      /^[[{]/.test(one) ? `\`\`\`json\n${JSON.stringify(JSON.parse(one), null, 2)}\n\`\`\`` : `\`\`\`\n${one}\n\`\`\``,
    )
    .join('\n');
}

export function openapi(tools: readonly Tool[], shown: ReadonlyMap<string, Shown>, instructions: string): Json {
  const byName = new Map(tools.map((tool) => [tool.name, tool]));
  const schemas: Json = {};
  const paths: Json = {};
  const refusals = {
    400: ref('BadRequest', 'responses'),
    401: ref('SignInFirst', 'responses'),
    403: ref('OtherSite', 'responses'),
  };

  // Signing in -----------------------------------------------------------------------------------------------------------------

  const discovery = { security: [], tags: ['Sign in'] };
  paths['/.well-known/oauth-protected-resource/mcp'] = {
    get: {
      ...discovery,
      operationId: 'getResourceMetadata',
      summary: 'Where to sign in for /mcp (RFC 9728)',
      responses: { 200: asJson(ref('ResourceMetadata'), 'The address of the sign-in server') },
    },
  };
  paths['/.well-known/oauth-protected-resource'] = {
    get: {
      ...discovery,
      operationId: 'getResourceMetadataAtRoot',
      summary: 'The same, at the address that some clients ask',
      responses: { 200: asJson(ref('ResourceMetadata'), 'The address of the sign-in server') },
    },
  };
  paths['/.well-known/oauth-authorization-server'] = {
    get: {
      ...discovery,
      operationId: 'getServerMetadata',
      summary: 'What the sign-in server offers (RFC 8414)',
      responses: { 200: asJson({ type: 'object', additionalProperties: true }, 'Its addresses and abilities') },
    },
  };
  paths['/oauth/register'] = {
    post: {
      ...discovery,
      operationId: 'registerClient',
      summary: 'Register a program (RFC 7591)',
      description: 'Once per program. Addresses to return to are https, or http on this computer. At most 20 a minute.',
      requestBody: {
        required: true,
        content: {
          'application/json': {
            schema: {
              type: 'object',
              required: ['redirect_uris'],
              properties: {
                client_name: text('Shown to the owner', { maxLength: 200 }),
                redirect_uris: { type: 'array', minItems: 1, maxItems: 10, items: text('', { format: 'uri' }) },
              },
            },
            example: { client_name: 'My script', redirect_uris: ['http://localhost:33418/callback'] },
          },
        },
      },
      responses: {
        201: asJson(
          {
            type: 'object',
            required: ['client_id', 'redirect_uris'],
            properties: { client_id: text('For the next steps'), redirect_uris: { type: 'array', items: { type: 'string' } } },
          },
          'Registered',
        ),
        400: ref('OAuthRefusal', 'responses'),
      },
    },
  };
  const ask = (name: string, description: string, required = true, schema: Json = { type: 'string' }) => ({
    name,
    in: 'query',
    required,
    description,
    schema,
  });
  paths['/oauth/authorize'] = {
    get: {
      ...discovery,
      operationId: 'authorize',
      summary: 'Ask the owner, in a browser',
      description:
        'Open this in the browser of the owner. After signing in to the app they choose whether the program may read and change, only read, or neither. The browser then returns to `redirect_uri` with `code` and `state`, or with `error`.',
      parameters: [
        ask('response_type', '', true, { const: 'code' }),
        ask('client_id', 'From /oauth/register'),
        ask('redirect_uri', 'One that was registered. The port may differ on this computer.'),
        ask('code_challenge', 'SHA-256 of the code_verifier, base64url', true, { type: 'string', pattern: '^[\\w-]{43}$' }),
        ask('code_challenge_method', '', true, { const: 'S256' }),
        ask('state', 'Comes back unchanged', false),
        ask('scope', '`ledger:read` to ask only for reading', false),
        ask('resource', 'The address of /mcp', false),
      ],
      responses: {
        200: { description: 'The page that asks', content: { 'text/html': { schema: { type: 'string' } } } },
        303: { description: 'To the sign-in page of the app, or back to the program with an error' },
        400: { description: 'An unknown program or address. Nobody is sent on.' },
      },
    },
  };
  paths['/oauth/token'] = {
    post: {
      ...discovery,
      operationId: 'getToken',
      summary: 'Trade a code or a refresh token for tokens',
      description:
        'An access token lasts an hour. Each refresh token is replaced when it is used. A code or an old refresh token that turns up again later ends the access of that program.',
      requestBody: form(
        {
          grant_type: { enum: ['authorization_code', 'refresh_token'] },
          client_id: text('From /oauth/register'),
          code: text('For authorization_code'),
          redirect_uri: text('For authorization_code: the same as before'),
          code_verifier: text('For authorization_code'),
          refresh_token: text('For refresh_token'),
          resource: text('The address of /mcp'),
        },
        ['grant_type', 'client_id'],
      ),
      responses: { 200: asJson(ref('Tokens'), 'New tokens'), 400: ref('OAuthRefusal', 'responses') },
    },
  };
  paths['/oauth/revoke'] = {
    post: {
      ...discovery,
      operationId: 'revokeToken',
      summary: 'End a token',
      requestBody: form({ token: text('An access or refresh token') }, ['token']),
      responses: { 200: { description: 'It is of no use any more, if it ever was' } },
    },
  };

  // The protocol ---------------------------------------------------------------------------------------------------------------

  const answers = (example?: Json, refusal?: Json) => ({
    200: {
      description:
        'The answer. A tool that refuses also answers 200, with `isError: true` and the reason. A call that the protocol does not know has `error` instead of `result`.',
      content: {
        'application/json': {
          schema: ref('Answer'),
          ...(example && {
            examples: {
              answer: { summary: 'Done', value: example },
              ...(refusal && { refused: { summary: 'Refused', value: refusal } }),
            },
          }),
        },
        'text/event-stream': { schema: text('The same as one event, when the request accepts text/event-stream') },
      },
    },
    ...refusals,
  });
  paths['/mcp'] = {
    post: {
      tags: ['Protocol'],
      operationId: 'mcp',
      summary: 'The MCP server (JSON-RPC 2.0 over streamable HTTP)',
      description: `Every tool is called at this address. The other entries that begin with \`/mcp#\` describe one tool each. The part after \`#\` only tells them apart here and is not sent.\n\nThere are no sessions: \`tools/call\` works without \`initialize\`. What an agent is told when it connects:\n\n\`\`\`\n${instructions}\n\`\`\``,
      security: [{ oauth: ['ledger:read'] }, { accessToken: [] }],
      requestBody: {
        required: true,
        content: {
          'application/json': {
            schema: ref('Request'),
            examples: {
              initialize: {
                value: {
                  jsonrpc: '2.0',
                  id: 1,
                  method: 'initialize',
                  params: { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'my-script', version: '1.0' } },
                },
              },
              'tools/list': { value: { jsonrpc: '2.0', id: 1, method: 'tools/list', params: {} } },
              'tools/call': { value: request('get_overview', {}) },
              ping: { value: { jsonrpc: '2.0', id: 1, method: 'ping' } },
            },
          },
        },
      },
      responses: {
        ...answers(),
        202: { description: 'A notification was taken. It has no answer.' },
        413: { description: 'More than 4 MB. Send large files to /mcp/import.' },
        415: { description: 'The body is not application/json' },
      },
    },
  };

  // Tools ----------------------------------------------------------------------------------------------------------------------

  for (const [group, { tools: names }] of Object.entries(GROUPS))
    for (const name of names) {
      const tool = byName.get(name);
      const example = shown.get(name);
      if (!tool || !example) throw new Error(`${name} is not a tool, or was never called`);
      const reads = tool.annotations?.readOnlyHint === true;
      schemas[`${pascal(name)}Arguments`] = withoutDialect(tool.inputSchema);
      paths[`/mcp#${name}`] = {
        post: {
          tags: [group],
          operationId: name,
          summary: tool.title ?? name,
          description: [
            tool.description,
            reads
              ? '*Only reads.*'
              : tool.annotations?.destructiveHint
                ? '*Takes something back or hides it. Nothing is deleted.*'
                : '*Changes the ledger.*',
            `**The JSON in \`content[0].text\`** (long lists are shortened):\n${readable(example.answer)}`,
          ].join('\n\n'),
          security: [{ oauth: [reads ? 'ledger:read' : 'ledger:write'] }, { accessToken: [] }],
          requestBody: {
            required: true,
            content: {
              'application/json': {
                schema: {
                  type: 'object',
                  required: ['jsonrpc', 'id', 'method', 'params'],
                  properties: {
                    jsonrpc: { const: '2.0' },
                    id: { type: ['integer', 'string'] },
                    method: { const: 'tools/call' },
                    params: {
                      type: 'object',
                      required: ['name', 'arguments'],
                      properties: { name: { const: name }, arguments: ref(`${pascal(name)}Arguments`) },
                    },
                  },
                },
                example: request(name, example.args),
              },
            },
          },
          responses: answers(example.answer, example.refusal),
        },
      };
    }

  // For scripts ----------------------------------------------------------------------------------------------------------------

  const script = { tags: ['Scripts'], security: [{ uploadToken: [] }] };
  schemas['FilesRequest'] = inputOf(filesBody);
  schemas['ImportRequest'] = inputOf(importSchema);
  const unprocessable = asJson(ref('Refusal'), 'The ledger refused it, and says why');
  paths['/mcp/files'] = {
    post: {
      ...script,
      operationId: 'checkFiles',
      summary: 'Which files are known already',
      description: 'Up to 5000 at once, known by the SHA-256 of their content.',
      requestBody: {
        required: true,
        ...asJson(ref('FilesRequest'), undefined, { files: [{ sha256: 'a'.repeat(64), name: 'hdfc-2026-11.pdf', size: 48211 }] }),
      },
      responses: {
        200: asJson(
          {
            type: 'object',
            description: 'The names of the files by state',
            properties: Object.fromEntries(
              Object.entries(FILE_STATUS).map(([status, label]) => [
                status,
                { type: 'array', items: { type: 'string' }, description: label },
              ]),
            ),
          },
          'The names of the files by state',
          { done: ['hdfc-2026-11.pdf'] },
        ),
        ...refusals,
      },
    },
  };
  paths['/mcp/import'] = {
    post: {
      ...script,
      operationId: 'importLines',
      summary: 'Enter the lines of one file',
      description: 'The same as the tool import_file, for up to 5000 lines and 20 MB at once.',
      requestBody: {
        required: true,
        ...asJson(ref('ImportRequest'), undefined, {
          file: { sha256: 'a'.repeat(64), name: 'hdfc-2026-11.csv', kind: 'bank_statement', account: '1111' },
          rows: [{ key: '1', type: 'purchase', date: '2026-11-03', amount: '450', text: 'UPI-BLINKIT' }],
        }),
      },
      responses: { 200: asJson(ref('ImportReport'), 'What became of the lines'), 422: unprocessable, ...refusals },
    },
  };
  const uploadQuery = (name: string, description: string, schema: Json = { type: 'string' }) =>
    ask(name, description, false, schema);
  paths['/mcp/documents'] = {
    put: {
      ...script,
      operationId: 'putDocument',
      summary: 'Keep a file',
      description:
        'The body is the file itself. The same content is kept once. Without an owner, a file whose lines were imported goes with those payments.',
      parameters: [
        uploadQuery('name', 'File name with its ending, which says what it is'),
        uploadQuery('sha256', 'Of the content. Refused when what arrived is something else.'),
        uploadQuery('tag', 'Guessed from the name when left out', { enum: Object.keys(DOCUMENT_TAG) }),
        uploadQuery('transaction', 'ID of the transaction that it belongs to'),
        uploadQuery('item', 'Or ID of an item'),
        uploadQuery('account', 'Or ID of an account'),
      ],
      requestBody: { required: true, content: { 'application/octet-stream': { schema: { type: 'string', format: 'binary' } } } },
      responses: {
        200: asJson(ref('Document'), 'Kept'),
        413: { description: 'Larger than the server takes, which is 100 MB unless set otherwise' },
        422: unprocessable,
        ...refusals,
      },
    },
  };
  paths['/mcp/documents/{id}'] = {
    get: {
      ...script,
      operationId: 'getDocument',
      summary: 'Get a file back',
      parameters: [{ name: 'id', in: 'path', required: true, schema: { type: 'string' } }],
      responses: {
        200: {
          description: 'The file as it was kept',
          content: { 'application/octet-stream': { schema: { type: 'string', format: 'binary' } } },
        },
        401: refusals[401],
        403: refusals[403],
        404: asJson(ref('Refusal'), 'There is no such document'),
      },
    },
  };

  // Shared -----------------------------------------------------------------------------------------------------------------------

  const string = { type: 'string' };
  const count = { type: 'integer', minimum: 0 };
  Object.assign(schemas, {
    Request: {
      type: 'object',
      required: ['jsonrpc', 'method'],
      properties: {
        jsonrpc: { const: '2.0' },
        id: { type: ['integer', 'string'], description: 'Left out for a notification' },
        method: { type: 'string', examples: ['initialize', 'tools/list', 'tools/call', 'ping'] },
        params: { type: 'object' },
      },
    },
    Answer: {
      type: 'object',
      required: ['jsonrpc', 'id'],
      properties: {
        jsonrpc: { const: '2.0' },
        id: { type: ['integer', 'string', 'null'] },
        result: ref('ToolResult'),
        error: {
          type: 'object',
          required: ['code', 'message'],
          properties: { code: { type: 'integer', examples: [-32601, -32602] }, message: string },
        },
      },
    },
    ToolResult: {
      type: 'object',
      description: 'For tools/call. Other methods have a result of their own.',
      properties: {
        isError: { type: 'boolean', description: 'True when the tool refused' },
        content: {
          type: 'array',
          items: {
            oneOf: [
              {
                type: 'object',
                title: 'Text',
                required: ['type', 'text'],
                properties: { type: { const: 'text' }, text: text('JSON, or plain text for a guide, a document or a refusal') },
              },
              {
                type: 'object',
                title: 'Picture',
                required: ['type', 'data', 'mimeType'],
                properties: { type: { const: 'image' }, data: text('Base64'), mimeType: string },
              },
              {
                type: 'object',
                title: 'File',
                required: ['type', 'resource'],
                properties: {
                  type: { const: 'resource' },
                  resource: { type: 'object', properties: { uri: string, mimeType: string, blob: text('Base64') } },
                },
              },
            ],
          },
        },
      },
      additionalProperties: true,
    },
    Refusal: { type: 'object', required: ['error'], properties: { error: text('The reason, for people') } },
    ResourceMetadata: {
      type: 'object',
      required: ['resource', 'authorization_servers'],
      properties: {
        resource: text('', { format: 'uri' }),
        authorization_servers: { type: 'array', items: string },
        scopes_supported: { type: 'array', items: string },
      },
    },
    Tokens: {
      type: 'object',
      required: ['access_token', 'token_type', 'expires_in', 'refresh_token', 'scope'],
      properties: {
        access_token: string,
        token_type: { const: 'Bearer' },
        expires_in: { type: 'integer', description: 'Seconds' },
        refresh_token: string,
        scope: { type: 'string', examples: ['ledger:read ledger:write'] },
      },
    },
    ImportReport: {
      type: 'object',
      required: ['file_id', 'status', 'saved', 'matched', 'already', 'open', 'open_total', 'notes'],
      properties: {
        file_id: string,
        status: { enum: Object.keys(FILE_STATUS) },
        saved: { ...count, description: 'New payments' },
        matched: { ...count, description: 'Payments that were there from another file' },
        already: { ...count, description: 'Lines that this file brought before' },
        open: {
          type: 'array',
          items: {
            type: 'object',
            required: ['key', 'reason'],
            properties: { key: string, reason: string },
            additionalProperties: true,
          },
        },
        open_total: count,
        notes: { type: 'array', items: string },
        statement_check: { type: 'object', description: 'Whether the lines of a statement add up', additionalProperties: true },
      },
    },
    Document: {
      type: 'object',
      required: ['id', 'name', 'type', 'bytes', 'added'],
      properties: {
        id: string,
        name: string,
        tag: { enum: Object.keys(DOCUMENT_TAG) },
        type: text('MIME type'),
        bytes: count,
        added: text('', { format: 'date' }),
      },
    },
  });

  return {
    openapi: '3.1.0',
    info: {
      title: 'My Expenses: API for AI agents',
      version: '1.0.0',
      description: `An MCP server with ${tools.length} tools, OAuth 2.1 sign-in, and addresses for scripts that send many files.\n\nAmounts are decimal strings in whole currency units. Dates are YYYY-MM-DD in the time zone of the ledger. The examples are made up.\n\nThe server answers programs, and the pages of its own address. It refuses pages of other sites, so send requests from a program such as Postman or curl rather than from an online editor.`,
    },
    servers: [
      { url: 'http://localhost:8090', description: 'On your own computer, with npm run local' },
      {
        url: 'https://{domain}',
        description: 'On your server',
        variables: { domain: { default: 'expenses.example.com', description: 'Your domain' } },
      },
    ],
    tags: [
      { name: 'Sign in', description: 'OAuth 2.1 with PKCE. MCP clients such as Claude do all of this by themselves.' },
      { name: 'Protocol', description: 'The one address of the MCP server.' },
      ...Object.entries(GROUPS).map(([name, { about }]) => ({ name, description: about })),
      { name: 'Scripts', description: 'Plain HTTP for many files. The token comes from the tool get_upload_access.' },
    ],
    paths,
    components: {
      securitySchemes: {
        oauth: {
          type: 'oauth2',
          description: 'PKCE with S256 is required, and there is no client secret.',
          flows: {
            authorizationCode: {
              authorizationUrl: '/oauth/authorize',
              tokenUrl: '/oauth/token',
              refreshUrl: '/oauth/token',
              scopes: { 'ledger:read': 'Read everything', 'ledger:write': 'Change everything' },
            },
          },
        },
        accessToken: { type: 'http', scheme: 'bearer', description: 'An access token from /oauth/token' },
        uploadToken: { type: 'http', scheme: 'bearer', description: 'From the tool get_upload_access. It lasts 12 hours.' },
      },
      responses: {
        BadRequest: asJson(ref('Refusal'), 'It could not be read, or a field is wrong'),
        SignInFirst: {
          ...asJson(ref('Refusal'), 'No token, or one that has ended'),
          headers: { 'WWW-Authenticate': { description: 'Where to sign in. Only at /mcp.', schema: string } },
        },
        OtherSite: asJson(ref('Refusal'), 'The request came from a page of another site'),
        OAuthRefusal: asJson(
          { type: 'object', required: ['error'], properties: { error: string, error_description: string } },
          'Refused',
          { error: 'invalid_grant', error_description: 'Sign in again' },
        ),
      },
      schemas,
    },
  };
}
