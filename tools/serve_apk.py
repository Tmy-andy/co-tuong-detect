# Static server for tools/dist with the Android package MIME type so phones keep the .apk name
import functools
import http.server
import os
import sys


class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map,
                      ".apk": "application/vnd.android.package-archive"}

    def end_headers(self):
        if self.path.split("?")[0].endswith(".apk"):
            self.send_header("Content-Disposition", f'attachment; filename="{os.path.basename(self.path.split("?")[0])}"')
        super().end_headers()


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8000
    root = os.path.join(os.path.dirname(os.path.abspath(__file__)), "dist")
    handler = functools.partial(Handler, directory=root)
    http.server.ThreadingHTTPServer(("0.0.0.0", port), handler).serve_forever()


if __name__ == "__main__":
    main()
