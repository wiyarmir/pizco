// Mocha's browser default (2 s) is shorter than this module's real-clock and generated suites need.
config.client = config.client || {};
config.client.mocha = Object.assign({}, config.client.mocha, { timeout: 15000 });
