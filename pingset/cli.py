"""CLI entrypoint for Pingset (`pingset serve`, `pingset admin`)."""

from __future__ import annotations

import argparse
import os
import sys

import uvicorn

from pingset import __version__, people
from pingset.accounts_here import Accounts, PingsetPeople
from pingset.agents import AgentStore
from pingset.app import create_app
from pingset.config import load_settings
from pingset.db import Database
from pingset.logs import log_config


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="pingset",
        description="Pingset — Your private line, hosted at home.",
    )
    parser.add_argument(
        "--version",
        action="version",
        version=f"pingset {__version__}",
    )
    sub = parser.add_subparsers(dest="command")

    serve_cmd = sub.add_parser("serve", help="Run the Pingset server")
    serve_cmd.add_argument(
        "--host",
        default=os.environ.get("PINGSET_BIND", "0.0.0.0"),
        help="Bind host (default: 0.0.0.0 or PINGSET_BIND)",
    )
    serve_cmd.add_argument(
        "--port",
        type=int,
        default=int(os.environ.get("PINGSET_PORT", "8850")),
        help="Bind port (default: 8850 or PINGSET_PORT)",
    )
    serve_cmd.add_argument(
        "--data-dir",
        default=None,
        help="Override PINGSET_DATA directory",
    )
    serve_cmd.add_argument(
        "--log-level",
        default="info",
        choices=["critical", "error", "warning", "info", "debug"],
        help="Uvicorn log level",
    )
    people.add_command(sub)
    return parser


def _admin(args: argparse.Namespace) -> int:
    settings = load_settings()
    db = Database(settings.db_path)
    accounts = Accounts(db, PingsetPeople(db, settings.media_dir), AgentStore(db), lambda: False)
    return people.run_command(args, accounts.people, accounts.set_password)


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)

    if args.command == "serve":
        if args.data_dir:
            os.environ["PINGSET_DATA"] = args.data_dir
        app = create_app(data_dir=args.data_dir)
        uvicorn.run(
            app,
            host=args.host,
            port=args.port,
            log_level=args.log_level,
            log_config=log_config(),
        )
        return 0
    if args.command == "admin":
        return _admin(args)

    parser.print_help()
    return 0


if __name__ == "__main__":
    sys.exit(main())
