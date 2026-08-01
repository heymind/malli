(ns malli.sci
  (:require #?@(:org.babashka/nbb []
                :cljd []
                :default [[borkdude.dynaload :as dynaload]])))

(defn evaluator [options fail!]
  #?(:org.babashka/nbb
     (fn []
       (fn [form]
         (load-string (str "(ns user (:require [malli.core :as m]))\n" form))))
     :bb
     (fn []
       (fn [form]
         (load-string (str "(ns user (:require [malli.core :as m]))\n" form))))
     ;; cljd: sci can't run on Dart, degrade to the designed fail! path
     :cljd (fn [] fail!)
     :default (let [eval-string* (dynaload/dynaload 'sci.core/eval-string* {:default nil})
                    init (dynaload/dynaload 'sci.core/init {:default nil})
                    fork (dynaload/dynaload 'sci.core/fork {:default nil})]
                (fn [] (if (and @eval-string* @init @fork)
                         (let [ctx (init options)]
                           (eval-string* ctx "(alias 'm 'malli.core)")
                           (fn eval [s]
                             (eval-string* (fork ctx) (str s))))
                         fail!)))))
