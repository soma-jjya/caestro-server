#!/usr/bin/env python3
"""AWS Secrets Manager 에서 받은 비밀값 JSON({"키": "값", ...})을 스프링 .properties 로 바꾼다.

사용(VM 안): python3 secret-to-properties.py secrets/aws-secret.json > secrets/application-oci.properties
값은 화면에 찍지 않는다(표준 출력은 파일로 돌린다). 끝나면 키 이름과 개수만 표준 오류로 알려 준다.
DB · Redis · 저장소 연결 키는 뺀다 — docker-compose.yml 의 환경 변수가 OCI 값으로 준다.
"""
import json, sys

SKIP_PREFIXES = ('spring.datasource.', 'spring.data.redis.', 'spring.cloud.aws.')


def escape(value: str) -> str:
    out = []
    for i, ch in enumerate(value):
        if ch == '\\':
            out.append('\\\\')
        elif ch == '\n':
            out.append('\\n')
        elif ch == '\r':
            out.append('\\r')
        elif ch == '\t':
            out.append('\\t')
        elif ch == ' ' and i == 0:
            out.append('\\ ')
        elif ord(ch) > 126:
            out.append('\\u%04x' % ord(ch)) if ord(ch) <= 0xFFFF else out.append(ch.encode('utf-16', 'surrogatepass').decode('utf-16'))
        else:
            out.append(ch)
    return ''.join(out)


def main():
    data = json.load(open(sys.argv[1], encoding='utf-8'))
    kept, skipped = [], []
    for key in sorted(data):
        if key.startswith(SKIP_PREFIXES):
            skipped.append(key)
            continue
        value = data[key]
        if not isinstance(value, str):
            value = json.dumps(value, ensure_ascii=False)
        print(f'{key}={escape(value)}')
        kept.append(key)
    print(f'옮긴 키 {len(kept)}개: {", ".join(kept)}', file=sys.stderr)
    if skipped:
        print(f'뺀 키 {len(skipped)}개(환경 변수가 대신함): {", ".join(skipped)}', file=sys.stderr)


if __name__ == '__main__':
    main()
