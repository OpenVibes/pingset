FROM python:3.13-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PINGSET_DATA=/data
RUN pip install --no-cache-dir \
    "fastapi>=0.115" "uvicorn[standard]>=0.30" "pydantic>=2.7" \
    "python-multipart>=0.0.12" "httpx>=0.27" "mcp>=1.2,<2" \
    "pillow>=10.0" "pytest>=8.0"
WORKDIR /src
COPY pyproject.toml README.md LICENSE CONTRACT.md ./
COPY pingset ./pingset
COPY tests ./tests
RUN pip install --no-cache-dir --no-deps . \
 && useradd --uid 1000 --create-home pingset \
 && mkdir -p /data && chown pingset /data
USER pingset
EXPOSE 8850
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s \
  CMD python -c "import os,urllib.request;urllib.request.urlopen('http://127.0.0.1:%s/api/v1/health' % os.environ.get('PINGSET_PORT','8850'))"
CMD ["sh", "-c", "exec pingset serve --host ${PINGSET_BIND:-0.0.0.0} --port ${PINGSET_PORT:-8850}"]
