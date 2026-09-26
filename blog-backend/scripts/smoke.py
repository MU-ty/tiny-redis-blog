"""Run against an already running backend; creates and deletes its own articles."""
import argparse
import json
import urllib.request
import urllib.error


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', default='http://127.0.0.1:8080')
    args = parser.parse_args()
    ids = []

    def request(method, path, data=None, token=None):
        raw = None if data is None else json.dumps(data, ensure_ascii=False).encode()
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        req = urllib.request.Request(args.base + path, data=raw, method=method, headers=headers)
        try:
            response = urllib.request.urlopen(req, timeout=15)
        except urllib.error.HTTPError as e:
            response = e
        with response:
            body = response.read()
            return response.status, response.headers, json.loads(body) if body else None

    status, _, session = request('POST', '/api/auth/register', {
        'username': 'smoke_owner', 'password': 'RedisDemo123!', 'nickname': '测试作者',
    })
    if status == 409:
        status, _, session = request('POST', '/api/auth/login', {'username': 'smoke_owner', 'password': 'RedisDemo123!'})
    assert status == 200, (status, session)
    token = session['token']

    try:
        for title in ['Spring 与 Redis', 'MySQL 持久化']:
            status, headers, body = request('POST', '/api/articles', {'title': title, 'content': '正文\n二进制安全 UTF-8', 'author': '学习者'}, token)
            assert status == 201, (status, body)
            ids.append(body['id'])
        first, second = ids
        status, headers, body = request('GET', f'/api/articles/{first}')
        assert status == 200 and headers['X-Cache'] == 'MISS', (status, dict(headers), body)
        status, headers, body = request('GET', f'/api/articles/{first}')
        assert status == 200 and headers['X-Cache'] == 'HIT', (status, dict(headers), body)
        request('GET', f'/api/articles/{first}')
        request('GET', f'/api/articles/{second}')
        status, _, hot = request('GET', '/api/articles/hot?limit=50')
        assert status == 200 and hot['available'], hot
        scores = {item['article']['id']: item['views'] for item in hot['items']}
        assert scores[first] == 3 and scores[second] == 1, hot
        status, _, _ = request('PUT', f'/api/articles/{first}', {'title': '更新标题', 'content': '新正文', 'author': '学习者', 'version': 0}, token)
        assert status == 200
        status, headers, body = request('GET', f'/api/articles/{first}')
        assert status == 200 and headers['X-Cache'] == 'MISS' and body['title'] == '更新标题'
        status, _, _ = request('PUT', f'/api/articles/{first}', {'title': '旧版本', 'content': '不应覆盖', 'author': '学习者', 'version': 0}, token)
        assert status == 409
        assert request('GET', '/api/articles?size=999')[0] == 400
        assert request('DELETE', f'/api/articles/{first}', token=token)[0] == 204
        assert request('GET', f'/api/articles/{first}')[0] == 404
        print('PASS: publish, UTF-8, cache MISS/HIT, sorted-set popularity, update invalidation, optimistic lock, validation, delete')
    finally:
        for article_id in ids:
            request('DELETE', f'/api/articles/{article_id}', token=token)


if __name__ == '__main__':
    main()
