{
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { nixpkgs, ... }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" "aarch64-darwin" "x86_64-darwin" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f nixpkgs.legacyPackages.${system});
      # Ghostty and Claude Code stay the user's own: sessions open in the terminal they already run.
      deps = pkgs: [ pkgs.nodejs pkgs.gh ];
      # Squint compiles the platform and components to JavaScript. Not in nixpkgs, and needs
      # nothing beyond node.
      squint = pkgs: pkgs.fetchzip {
        url = "https://registry.npmjs.org/squint-cljs/-/squint-cljs-0.16.217.tgz";
        hash = "sha256-9TDEtg3zTnOJDSadWOcD0z5lA9FXKdKVSbp4qR9WIKo=";
      };
      # The platform and shared components, compiled, as the desktop app carries them.
      # Squint's runtime is copied rather than linked, as Tauri leaves links out of the app's resources.
      server = pkgs: pkgs.runCommand "project-graph-server" { nativeBuildInputs = [ pkgs.nodejs ]; SQUINT_DIR = squint pkgs; } ''
        node ${./.}/bin/build.mjs $out ${./.} platform components
        rm $out/node_modules/squint-cljs
        mkdir -p $out/node_modules/squint-cljs
        cp -R $SQUINT_DIR/package.json $SQUINT_DIR/core.js $SQUINT_DIR/string.js $SQUINT_DIR/src $out/node_modules/squint-cljs/
      '';
      # The desktop app, carrying the server and nixpkgs' Node as `bb app` does with the official one.
      # Unsigned: an app built on the machine that runs it isn't stopped by Gatekeeper.
      app = pkgs: let inherit (pkgs) lib stdenv; in pkgs.rustPlatform.buildRustPackage {
        pname = "project-graph";
        version = "0.1.0";
        src = ./.;
        cargoRoot = "src-tauri";
        buildAndTestSubdir = "src-tauri";
        cargoLock.lockFile = ./src-tauri/Cargo.lock;
        nativeBuildInputs = [ pkgs.cargo-tauri.hook pkgs.pkg-config ] ++ lib.optionals stdenv.isLinux [ pkgs.wrapGAppsHook3 ];
        buildInputs = lib.optionals stdenv.isLinux [ pkgs.webkitgtk_4_1 pkgs.gtk3 pkgs.libsoup_3 pkgs.glib-networking pkgs.openssl ];
        preBuild = ''
          mkdir -p src-tauri/binaries src-tauri/resources
          cp ${pkgs.nodejs}/bin/node src-tauri/binaries/project-graph-node-${stdenv.hostPlatform.rust.rustcTarget}
          cp -R ${server pkgs} src-tauri/resources/server
          chmod -R u+w src-tauri/binaries src-tauri/resources
        '';
        tauriBuildFlags = [ "--config" ''{"bundle":{"macOS":{"signingIdentity":null}}}'' ];
        doCheck = false;
        meta.mainProgram = "project-graph";
      };
    in {
      packages = forAllSystems (pkgs: {
        # Reads secrets.edn and mine/ (your config and components) from the directory it is started in.
        default = pkgs.writeShellApplication {
          name = "project-graph";
          runtimeInputs = deps pkgs;
          text = ''
            export SQUINT_DIR=${squint pkgs}
            export PROJECT_GRAPH_ROOT=${./.}
            exec bash ${./.}/bin/serve "$@"
          '';
        };
        app = app pkgs;
      });
      apps = forAllSystems (pkgs: {
        app = {
          type = "app";
          program = if pkgs.stdenv.isDarwin
            then "${app pkgs}/Applications/ProjectGraph.app/Contents/MacOS/project-graph"
            else "${app pkgs}/bin/project-graph";
        };
      });
      devShells = forAllSystems (pkgs: {
        # The Rust side builds the desktop app (bb app).
        default = pkgs.mkShell {
          packages = deps pkgs ++ [ pkgs.babashka pkgs.rustc pkgs.cargo pkgs.cargo-tauri ];
          SQUINT_DIR = squint pkgs;
        };
      });
    };
}
