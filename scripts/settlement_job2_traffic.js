import http from 'k6/http';
import exec from 'k6/execution';
import { SharedArray } from 'k6/data';
import { Counter, Trend } from 'k6/metrics';

const config = JSON.parse(open('/input/traffic.json'));
const sellers = new SharedArray('sellers', () => JSON.parse(open('/input/sellers.json')));
const payouts = new SharedArray('payouts', () => JSON.parse(open('/input/payouts.json')));
const large = sellers.filter(seller => seller.tier === 'large');
const others = sellers.filter(seller => seller.tier !== 'large');
const api = 'http://settlement:9002';
const fixtures = api + '/api/v1/dev/settlements/benchmark/job2';
const started = new Counter('settlement_requests_started');
const elapsed = new Trend('settlement_request_elapsed_ms', true);

const scenarios = {};
for (const [name, rate] of Object.entries(config.rates)) {
    if (rate > 0) {
        scenarios[name] = {
            executor: 'constant-arrival-rate', exec: name, rate, timeUnit: '1s',
            // k6 requires a duration. The benchmark runner stops traffic after each case.
            duration: '8760h', preAllocatedVUs: Math.max(4, rate * 2),
            maxVUs: Math.max(4, rate * (config.requestTimeoutSeconds + 1)),
            gracefulStop: config.requestTimeoutSeconds + 's',
        };
    }
}
export const options = {
    scenarios, discardResponseBodies: true,
    systemTags: ['scenario', 'status', 'name', 'method', 'expected_response'],
};

function send(method, url, expected, tags, headers = {}, body = null) {
    if (exec.scenario.iterationInTest === 0) console.info('job2-load-start-' + exec.scenario.name);
    const at = Date.now();
    started.add(1, tags);
    const response = http.request(method, url, body, {
        headers, timeout: config.requestTimeoutSeconds + 's', tags: {name: exec.scenario.name},
    });
    elapsed.add(Date.now() - at, {
        ...tags, outcome: response.status === expected ? 'success' : 'error',
        error_code: String(response.error_code || 0),
    });
}

function delivery() {
    const i = exec.scenario.iterationInTest;
    return {sequence: i % 10 === 9 ? i - 5 : i, delivery: i % 10 === 9 ? 'replay' : 'new'};
}

export function statistics() {
    const i = exec.scenario.iterationInTest;
    const period = config.statisticsLargeSellerEvery;
    const cycle = Math.floor(i / period);
    let seller = sellers[i % sellers.length];
    if (large.length && others.length) {
        seller = i % period === 0 ? large[cycle % large.length] : others[(i - cycle - 1) % others.length];
    }
    send('GET', api + config.reportPath, 200, {seller_tier: seller.tier}, {'X-User-Id': seller.id});
}

export function targetEvents() {
    const d = delivery();
    const refund = d.sequence % 10 === 8;
    const original = refund ? d.sequence - 1 : d.sequence;
    const seller = sellers[original % sellers.length];
    const url = fixtures + '/target-events?sellerId=' + seller.id + '&productId=' + seller.productId
        + '&sequence=' + d.sequence + '&occurredOn=' + config.occurredOn + '&refund=' + refund;
    send('POST', url, 204, {delivery: d.delivery, kind: refund ? 'refund' : 'payment'});
}

export function payoutWebhooks() {
    const d = delivery();
    const item = payouts[d.sequence];
    if (!item) exec.test.abort('Distinct payout fixtures exhausted. Increase --webhook-fixtures.');
    send('POST', api + config.webhookPath, 200, {delivery: d.delivery}, item.headers, item.body);
}
