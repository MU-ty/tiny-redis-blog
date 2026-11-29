"""End-to-end verification for Redis session, Lua, Set/ZSet, Feed, Bitmap, HLL and Stream."""
import json
import time
import urllib.error
import urllib.request
import http.cookiejar

BASE = 'http://127.0.0.1:8080'
PASSWORD = 'RedisDemo123!'


def client():
    jar = http.cookiejar.CookieJar()
    return urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))


def request(opener, method, path, data=None, token=None):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    raw = None if data is None else json.dumps(data, ensure_ascii=False).encode()
    req = urllib.request.Request(BASE + path, data=raw, method=method, headers=headers)
    try:
        response = opener.open(req, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        body = response.read()
        return response.status, json.loads(body) if body else None


def session(opener, username, nickname):
    status, body = request(opener, 'POST', '/api/auth/register', {
        'username': username, 'password': PASSWORD, 'nickname': nickname,
    })
    if status == 409:
        status, body = request(opener, 'POST', '/api/auth/login', {'username': username, 'password': PASSWORD})
    assert status == 200, (status, body)
    return body


def main():
    alice_client, bob_client = client(), client()
    alice = session(alice_client, 'redis_alice', 'Redis Alice')
    bob = session(bob_client, 'redis_bob', 'Redis Bob')
    alice_token, bob_token = alice['token'], bob['token']
    alice_id = alice['user']['id']

    status, following = request(bob_client, 'PUT', f'/api/users/{alice_id}/following', token=bob_token)
    assert status == 200, (status, following)
    if not following['following']:
        status, following = request(bob_client, 'PUT', f'/api/users/{alice_id}/following', token=bob_token)
    assert following['following']
    status, following = request(bob_client, 'GET', f'/api/users/{alice_id}/following', token=bob_token)
    assert status == 200 and following['following'], following

    status, article = request(alice_client, 'POST', '/api/articles', {
        'title': 'Redis 社交能力联调', 'content': 'Session、Lua、Feed、Bitmap、HLL 与 Stream。', 'author': 'Redis Alice',
    }, alice_token)
    assert status == 201, (status, article)
    article_id = article['id']
    try:
        status, forbidden = request(bob_client, 'PUT', f'/api/articles/{article_id}', {
            'title': '不允许的修改', 'content': '其他用户不能覆盖正文', 'author': 'Redis Bob', 'version': 0,
        }, bob_token)
        assert status == 403, (status, forbidden)

        for _ in range(40):
            status, feed = request(bob_client, 'GET', '/api/feed', token=bob_token)
            assert status == 200, (status, feed)
            if any(item['id'] == article_id for item in feed['items']):
                break
            time.sleep(.25)
        else:
            raise AssertionError(f'Article {article_id} did not reach the follower feed: {feed}')

        status, liked = request(bob_client, 'PUT', f'/api/articles/{article_id}/likes', token=bob_token)
        assert status == 200
        if not liked['liked']:
            status, liked = request(bob_client, 'PUT', f'/api/articles/{article_id}/likes', token=bob_token)
        assert liked['liked'] and liked['count'] >= 1, liked

        status, checkin = request(bob_client, 'POST', '/api/check-ins', token=bob_token)
        assert status == 200 and checkin['consecutiveDays'] >= 1, checkin

        status, detail = request(bob_client, 'GET', f'/api/articles/{article_id}', token=bob_token)
        assert status == 200, detail
        status, me = request(bob_client, 'GET', '/api/auth/me', token=bob_token)
        assert status == 200 and me['username'] == 'redis_bob', me
        status, uv = request(bob_client, 'GET', '/api/metrics/uv/today', token=bob_token)
        assert status == 200 and uv['uv'] >= 1, uv

        daily = []
        for _ in range(20):
            time.sleep(.25)
            status, daily = request(bob_client, 'GET', f'/api/articles/{article_id}/views/daily', token=bob_token)
            if daily:
                break
        assert status == 200 and daily[0]['views'] >= 1, daily
        print('PASS: follow status/toggle, article ownership, Redis session, Feed/likes, Bitmap, HLL and Stream')
    finally:
        request(alice_client, 'DELETE', f'/api/articles/{article_id}', token=alice_token)


if __name__ == '__main__':
    main()
