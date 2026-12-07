-- 차단 주소(URL) 패턴: 구글 검색 AI 모드처럼 도메인으로는 막을 수 없는 주소를 Chrome/Edge 정책 형식으로 저장한다.
ALTER TABLE exam_policy ADD COLUMN IF NOT EXISTS blocked_urls TEXT NOT NULL DEFAULT 'google.com/search@udm=50';
