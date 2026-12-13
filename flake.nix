{
  description = "Spring Cloud Gateway Server WebMVC sample: JDK 17, Task, and the container and AWS tools";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs =
    { nixpkgs, ... }:
    let
      supportedSystems = [
        "x86_64-linux"
        "aarch64-linux"
      ];
      forAllSystems = nixpkgs.lib.genAttrs supportedSystems;
    in
    {
      # `nix develop` gives the tools the Taskfile.yml tasks call. Podman itself is the system's
      # (on NixOS: virtualisation.podman.enable), since it needs the host's container runtime.
      devShells = forAllSystems (
        system:
        let
          pkgs = nixpkgs.legacyPackages.${system};
          # The build compiles and tests with JDK 17 through Maven Toolchains (pom.xml).
          jdk = pkgs.temurin-bin-17;
        in
        {
          default = pkgs.mkShell {
            packages = with pkgs; [
              jdk
              go-task
              podman-compose
              awscli2
              python3Packages.cfn-lint
              openssl
              jq
              python3
              git
            ];
            # The JDK setup hook does not override an existing JAVA_HOME.
            JAVA_HOME = jdk.home;
          };
        }
      );
    };
}
